# parley-net

A small Java framework for writing both ends of line based network protocols such as
FTP, SMTP or POP3: a client sends a command line, the server answers with a reply code
and text.

The framework handles the sockets, threads, TLS (from the first byte or with STARTTLS),
authentication, time-outs and limits. You write the commands.

The server is `ParleyServer`. It reads and writes all its connections through one hub (parley-core's
`Hub`, non-blocking underneath), and runs your protocol in one of two ways: see
[How a protocol runs](#how-a-protocol-runs).

- Java 11 or later
- Depends on [`parley-core`](https://github.com/parley-project/parley-core),
  [`parley-io`](https://github.com/parley-project/parley-io),
  [`parley-files`](https://github.com/parley-project/parley-files) and
  [`parley-iam`](https://github.com/parley-project/parley-iam)
- Apache License 2.0

## Installation

parley-net is part of **Parley**, a family of Java libraries for implementing internet
protocols. Released versions are on Maven Central, so no extra repository is needed. This
README describes 2.0.0 (not released yet):

```xml
<dependency>
    <groupId>us.bringardner.parley</groupId>
    <artifactId>parley-net</artifactId>
    <version>2.0.0</version>
</dependency>
```

> parley-net was previously `us.bringardner:bjl_net_framework` (BjlNetFramework), with
> packages under `us.bringardner.net.framework`. Moving over means changing the dependency and
> replacing `us.bringardner.net.framework` with `us.bringardner.parley.net` in imports and in
> property names that start with a class name.

## How it fits together

| Server side | |
|---|---|
| `Server` | The interface a server implements: life cycle, settings, limits, the connection count and list, and `stop(timeout)`. Code that only starts, configures or looks at a server holds this. |
| `ParleyServer` | Accepts connections on one or more ports and gives each one a processor. |
| `FrameDecoder` (`LineDecoder`, `LengthFieldDecoder`) | Cuts a stream that supports mark and reset into frames, for code that reads a stream (a blocking processor, say). The hub has its own decoders for byte buffers (`IFrameDecoder`). |
| `IConnection` (`HubLineConnection`) | A processor's connection; reads and writes lines (CR LF or LF). A protocol that isn't framed in lines overrides `ParleyServer.newConnection`. |
| `IProcessorFactory` → `AbstractCommandProcessor` | Reads a line, finds the command, checks permission, runs it. |
| `ICommandFactory` → `ICommand` | Your protocol: one `ICommand` per command. |
| parley-iam's `UserRegistry` (`FileUserRegistry`, `PropertiesUserRegistry`) | Users, passwords, groups and permissions. |

| Client side | |
|---|---|
| `CommandClient` | Connects, sends a command, reads the reply. |
| `SingleCommandResponse` / `MultiLineCommandResponse` | Parse `250 text` or `250-...` / `250 last` replies. |
| `DynamicTrustManager` | Decides which server certificates to trust. |
| `UpstreamHealth` | Tracks one upstream server (a name server, a relay, a mirror): smoothed response time, hold-off after repeated failures, probing when all are down. |

| Both | |
|---|---|
| `FatalErrorHandler` | Logs errors that kill a thread; on a JVM error (`OutOfMemoryError`) halts the process so a supervisor restarts it. |

## A minimal echo server and client

The server below has two commands. `LOGIN user password` logs the session in; `ECHO text`
answers with the text, and only a logged-in user who holds the permission `echo` may use it.

```java
// LOGIN user password: needs no permission, so anyone may try
ICommand login = new ICommand() {
    public String getName() {
        return "LOGIN";
    }

    public ParleyPermission getPermission() {
        return null;
    }

    public boolean requiresAuthorization() {
        return false;
    }

    public void execute(ICommandProcessor processor, IRequestContext context) throws IOException {
        String user = context.getNextToken();
        String password = context.getNextToken();
        if (user == null || password == null) {
            processor.reply(REPLY_500_GENERIC_ERROR, "LOGIN user password");
            return;
        }
        // The one way a session logs in: the session's authenticate
        AuthenticationResult result = processor.authenticate(
                new PasswordCredential(user, password.toCharArray(), processor.getRequester()));
        if (result.getStatus() == AuthenticationResult.Status.AUTHENTICATED) {
            processor.reply(REPLY_200_GENERIC_OK, "Logged in as " + processor.getPrincipal().getName());
        } else if (result.getStatus() == AuthenticationResult.Status.UNAVAILABLE) {
            processor.reply(REPLY_400_GENERIC_TEMPORARY_ERROR, "Try again later");
        } else {
            // the framework has already counted the failure and waited the delay
            processor.reply(REPLY_500_GENERIC_ERROR, "Login failed");
        }
    }
};

// ECHO text: needs the permission "echo" (requiresAuthorization() is true by default)
ICommand echo = new ICommand() {
    public String getName() {
        return "ECHO";
    }

    public ParleyPermission getPermission() {
        return new BasicParleyPermission("echo", null);
    }

    public void execute(ICommandProcessor processor, IRequestContext context) throws IOException {
        processor.reply(REPLY_200_GENERIC_OK, context.getRemainingTokens());
    }
};

// The users: the application makes and fills the registry; the framework only reads it
BasicUserRegistry users = new BasicUserRegistry();
EntityId aliceId = EntityId.random();
users.addPrincipal(BasicParleyPrincipal.user(aliceId, "alice"));
users.setPassword(aliceId, "secret".toCharArray());
users.grant(aliceId, new BasicParleyPermission("echo", null));

ParleyServer server = new ParleyServer(2525, "EchoServer");
server.setUserRegistry(users);

server.setProcessorFactory(new IProcessorFactory() {
    public IProcessor getProcessor() {
        return new AbstractCommandProcessor() {
            @Override
            public String translateResponseCode(int code) {
                return String.valueOf(code);
            }

            @Override
            protected void sendGreeting() throws IOException {
                reply("220 Echo server ready");
            }

            @Override
            public ICommandFactory getCommandFactory() {
                return new ICommandFactory() {
                    public ICommand getCommand(IRequestContext context) {
                        String name = context.getNextToken();
                        if ("LOGIN".equalsIgnoreCase(name)) {
                            return login;
                        }
                        if ("ECHO".equalsIgnoreCase(name)) {
                            return echo;
                        }
                        return null;   // unknown command: the framework replies 500
                    }
                };
            }
        };
    }
});
server.startAndWait(5000);   // throws if the server can't start (port in use, bad key store...)
```

```java
try (CommandClient client = new CommandClient("localhost", 2525)) {
    if (!client.connect()) {
        throw client.getLastConnectError();
    }
    System.out.println(client.readLine());                        // the greeting
    client.executeCommand("ECHO", "hello");                       // 500 ECHO not authorized
    client.executeCommand("LOGIN", "alice", "secret");            // 200 Logged in as alice
    ICommandResponse reply = client.executeCommand("ECHO", "hello", "world");
    if (reply.isPositive()) {
        System.out.println(reply.getResponseText());              // hello world
    }
}
```

`TestNetFramework` and `TestNetFrameworkWithPropertyAuth` in `src/test` are complete, runnable
servers of this kind: the first a plain echo server, the second with a login command and its users
read from properties (`PropertiesUserRegistry`).

Unknown commands get a `500` reply, and so does a command that throws a `RuntimeException`;
the session carries on. Only an I/O error ends a session.

### The session loop

`AbstractCommandProcessor.run()` is the one session loop for every protocol (FTP, POP3, SMTP and
IMAP use it). It sends the greeting, reads and runs one request after another, ends the session
after too many failed logins, and logs a failed TLS handshake as one line and a dropped connection
as a debug line. When the session ends, however it ends, it lets the protocol clean up and closes
the connection. A protocol overrides only what differs:

| Method | Default | Override it for |
|---|---|---|
| `sendGreeting()` | the greeting set with `setPendingGreeting` | the protocol's greeting, and checks of the client first (SMTP) |
| `readRequest()` | one text line, made a request by the request context factory | the protocol's framing (SMTP's byte lines, IMAP's literals); return null to end the session |
| `runRequest(request)` | the command factory's command, checked against the state machine and its permission | a protocol's own dispatch |
| `afterRequest()` | nothing | sending buffered replies (SMTP when the client has sent nothing more, IMAP always) |
| `isSessionEnding()` | false | ending the session after a goodbye (SMTP's 421, IMAP's LOGOUT) without `stop()` |
| `sessionEnded()` | nothing | releasing what the session holds (a mail transaction, a mailbox, a data connection) |
| `replyCommandFailed(request)` | `500` | the protocol's reply to a command that failed unexpectedly (FTP `451`, IMAP tagged `NO [SERVERBUG]`) |

**Idle sessions.** While it waits for a request, a session wakes every second
(`IDLE_POLL_MS`) and ends itself once `isIdleTooLong()` says the client has been quiet for longer
than the server's `maxIdleTime`, after the protocol's goodbye (`replyClosing(IDLE)`). A
session with a running task (an FTP transfer) isn't idle. `getLastActivityTime()` is the
connection's last read or write; a protocol that reads through its own streams returns theirs
(SMTP, IMAP), and its own reader checks `isIdleTooLong()` while it waits. The server also closes a
session that is idle while stuck in a command, such as a write to a client that stopped reading.

A protocol that reads and writes the socket through its own streams wraps their I/O errors in
`ConnectionLostException`, so a command's own error handling doesn't take a dropped connection for
a failed operation.

## TLS

**TLS from the first byte.** Give the server a key store and call `setSecure(true)`:

```java
server.setSecure(true);
server.setKeyStoreFileName("/server.p12");   // class path resource or file
server.setKeyStoreType("PKCS12");
server.setKeyStorePassword(password);
```

(or the `keyStoreName`, `keyStoreType` and `keyStorePassword` properties). The client
connects with a TLS socket factory: `client.setSocketFactory(sslContext.getSocketFactory())`.

**STARTTLS.** Return a server `SSLContext` from your `Connection.getSSLContext()`, and write
a command that replies and then calls `processor.getConnection().negotiateSecureSocket("TLS")`.
The client sends that command, then calls `client.negotiateSecureSocket("TLS")`.
A connection that is already secure refuses a second negotiation.

**Which server certificates the client trusts.** By default: the JVM trust store, and the
certificate must match the host name. For self-signed certificates either

- set a `CertificateValidator` with `DynamicTrustManager.setDefaultValidator(...)`. It is asked
  about unknown certificates and can accept once or always. `VisualCertificateValidator` asks the
  user in a dialog. Approvals are stored in `~/.parley/trusted-certificates` (or the file the system property
  `parley.net.client.trustFile` names) and apply only to that host;
- or give the client your own trust managers with `client.setContext(...)`;
- or, for testing only, `client.setTrustAllCertificates(true)`.

`client.setVerifyHostname(false)` turns off only the host name check.

## Authentication and permissions

Users, credentials and permissions are parley-iam's types (`UserRegistry`, `Credential`,
`ParleyPrincipal`, `ParleyPermission`, `Requester`). Give a server a registry with
`server.setUserRegistry(...)`, or name the class in the `authenticationProvider` property
(`AbstractNetServer.AUTHENTICATION_PROVIDER_PROPERTY`) or, for every server of an application, in
`parley.iam.registry`. The server makes it, when it starts, with the class's public no-argument
constructor and calls `initialize(<property prefix>)` so the registry reads its own settings; a registry that is
named and can't be made stops the server and says why. A registry the application gave always wins.
`FileUserRegistry` reads users from the file named by `<property prefix>.file` (for example
`parley.mail.pop3.file`), else by `parley.iam.registry.file`, and reads it again when it changes (every
`parley.net.acl.reloadInterval`); `PropertiesUserRegistry`
reads them from `<property prefix>.user0`, `.user1`, ... properties. The prefix is the server's
`getPropertyPrefix()`: the name given to `new ParleyServer(port, name)`, or the one a Parley
server sets, such as `parley.mail.pop3`. Each user is one line:

```
# name,  password,         permissions,   parameters
alice,   {PBKDF2}210000:..., ECHO|LOGIN,  home=/home/alice
```

The permissions are held on the server as a whole, and so hold on every resource of the server too; the parameters are the principal's attributes.
The file has no ids, so a user's id is `user:` and its name (a group's, `group:` and its name):
renaming someone in the file makes a new principal.

Store hashed passwords rather than plain text. Create the hash with

```
java -cp parley-net-2.0.0.jar:parley-core-2.0.0.jar:parley-iam-2.0.0.jar us.bringardner.parley.net.server.FileUserRegistry 'the password'
```

For SCRAM logins, `FileUserRegistry --scram 'the password'` prints the hash followed by SCRAM
credentials (`{PBKDF2}...;{SCRAM-SHA-256}...;{SCRAM-SHA-1}...`); paste the whole value into the
password field (and replace the whole field when the password changes: SCRAM credentials left from
the old password would still let it in). A plain text password serves SCRAM as it is. The registry offers
SCRAM (`supports(ProofCredential.class, StoredCredentialType.SCRAM_SHA_256)`) only when every user in the
file can use it, because a client that picks SCRAM can't fall back to a password for a user who has no
SCRAM credentials.

`FileUserRegistry` notices when its file changes (`initialize(File)` reads a file without a property naming it)
(checked at most every 15 seconds, set by `parley.net.acl.reloadInterval`, a duration such as `15s`; 0 turns it
off) and reads it again, so users added or removed take effect without a restart. A file that can't be read keeps
the users it had.

A user's groups are a `groups=` parameter, separated by `;`
(`tony@bringardner.us, {PBKDF2}..., READ|WRITE, groups=sales@bringardner.us;support@bringardner.us`);
`findGroups(principal)` returns them, and `findMembers(group)` the users whose lines name a group. In
this file groups grant nothing and don't nest: a user holds only the permissions on its own line. A
group with no members is kept on a line of its own, `group: sales@bringardner.us`.

`FileUserRegistry` is a parley-iam `UserRegistry` that can be changed. Its single-step methods (`createUser`, `createGroup`, `deletePrincipal`,
`setAttribute`, `addMember`, `removeMember`, `setPassword`, `removePassword` and `setEnabled`) don't check who is asking; they rewrite the
file (through a temporary file, keeping its other lines, comments, permissions and group), and every
registry reading the file sees the change at its next check. `setPassword` writes a `{PBKDF2}` hash with
SCRAM credentials; an empty password field means no password. `enabled=false` on a user's line turns it
off: it can't log in, holds nothing and isn't found, except by `findPrincipals`. A group's attributes go
on its own line (`group: sales@bringardner.us , key=val`). Only users can be members. The parameters
`groups` and `enabled` are the file's own, not attributes. Users read from a class path resource can't
be changed (`UnsupportedOperationException`).

`apply(principal, changes)` makes a whole change set for a user who is on and holds `admin` (`canModify(principal)`); anyone else gets false and nothing is written. `apply(changes)` is the same without the check. It makes a whole change set (a user with its password, attributes, groups and grants,
say) in one rewrite of the file: each step works on what the earlier ones did, and when a step fails nothing
is written. Each single-step method is one rewrite.

`grant` and `revoke` change a user's permissions
field, and `findGrants` lists it. The file keeps grants to users about the whole server only, so
`supportsGrant(toGroup, onResource)` is true only for `(false, false)`, and other grants are refused
(`IllegalArgumentException`).

A principal holds no secrets: the registry checks passwords, and hands out a stored secret only for a
proof the server runs (SCRAM credentials, and the plain text password for POP3's APOP, which works
only for users whose password is kept in plain text).

A registry is closed by whoever made it (`UserRegistry` is `Closeable`; the default `close()` does nothing): a
server closes the registry it made from `authenticationProvider` when it stops, and makes a new one if it starts
again; a registry given with `setUserRegistry` is yours to close once the server is done with it.

A session logs in only through `processor.authenticate(credential)` (`INioConnection.authenticate` for NIO),
with a credential made with `processor.getRequester()`:

```java
AuthenticationResult result = processor.authenticate(
    new PasswordCredential(user, password.toCharArray(), processor.getRequester()));
```

The result is AUTHENTICATED (the session is now logged in), REFUSED, UNSUPPORTED, or UNAVAILABLE when the
registry can't answer now (answer "try again later", without counting a failed login). `logout()` logs the
session out. A challenge and response (APOP, SSH keys) is a `ProofCredential` with the protocol's
`ProofVerifier` (parley-pop3's `ApopVerifier` for APOP); the server gets the stored secret, runs the verifier without
holding the registry, looks the principal up and tells the registry the outcome. Commands whose
`requiresAuthorization()` is true run only when `checkPermission(command.getPermission(), null)` allows it
(the registry's `checkPermission` answers; the server never compares permissions itself). A denial is
answered "not authorized" (`replyNotAuthorized`), and a registry that can't answer now gets a temporary error
(`replyPermissionUnavailable`). Logging in or checking a permission with no registry is an
`IllegalStateException` naming the `authenticationProvider` setting.

The server applies the login limits itself. A refused login is answered only after `loginFailureDelay`
(1 second by default), a successful one starts the count again, and an unavailable registry isn't counted.
After `maxLoginAttempts` refusals (3 by default) the connection is closed once the reply to the last one has
gone; a protocol adds a closing line of its own by overriding `replyTooManyLoginFailures()` (or
`INioHandler.onTooManyLoginFailures` on a non-blocking server, which holds the reply instead of sleeping).
A connection nobody has logged in to within `loginTimeLimit` (two minutes by default; 0 is no limit) is closed.

## Session state, capabilities and SASL

Three things nearly every line protocol needs are shared here, so each protocol only says
what is particular to it.

**Session state.** Define the states as an enum, return a `StateMachine` from
`AbstractCommandProcessor.getStateMachine()`, and have commands implement `IStatefulCommand`
to declare where they are valid. A command used in the wrong state is answered by
`replyInvalidState` (a generic 500 unless you override it) and never runs. Commands change the
state with `moveTo`, and `allow(from, to...)` lists the legal moves if you want them enforced.

**Capabilities.** `CapabilityRegistry` holds what the server offers and the conditions for
offering it; `resolve(processor)` gives a `CapabilitySet` for the session, which renders as
lines (`toLines()`, for EHLO, CAPA and FEAT) or one line (`toInline()`, for IMAP). A client
reads the same shape with `CapabilitySet.parseReply(reply, skipFirst, skipLast)`,
`parseLines` or `parseInline`, and tests it with `has("AUTH", "PLAIN")`.

**SASL.** `SaslMechanisms.standard()` lists the server mechanisms: SCRAM-SHA-256, SCRAM-SHA-1, PLAIN
and LOGIN; `offered(authenticator, tls)` gives the names to advertise, leaving out the
ones that send the secret in the clear unless the connection uses TLS. An `AUTH` command
finds the mechanism and runs it:

```java
ISaslMechanism mech = mechanisms.find(mechanismName);
SaslOutcome out = SaslServerDriver.authenticate(mech, authenticator, initialResponseOrNull,
    new ISaslChannel() {
        public void sendChallenge(String base64) throws IOException { processor.reply("334 " + base64); }
        public String readResponse() throws IOException { return connection.readLine(); }
    });
if (out.isSuccess()) { /* out.getUser() is who it is */ }
```

`ServerSaslAuthenticator` checks PLAIN and LOGIN against the server's user registry, and
serves SCRAM-SHA-1 and SCRAM-SHA-256 when the registry keeps SCRAM credentials for every user. Make it
with the session (`new ServerSaslAuthenticator(server, processor)`) and it logs the session in through
the session's `authenticate`. SCRAM proves the user without a password check, so on success call
`authenticator.verified(out.getUser())`, which goes through the same door. Make SCRAM credentials once with `ScramMechanism.SHA_256.newCredentials(password)` and
keep `credentials.format()`; `ScramCredentials.parse` (in parley-iam, `us.bringardner.parley.iam.ScramCredentials`) reads it back.
Clients use the mechanism's `client(...)` factory and `evaluateChallenge` for each server
challenge, or `SaslClients.choose` to pick the strongest the server offers.

CRAM-MD5 and XOAUTH2 are client sides only (`CramMd5Mechanism.client`, `XOAuth2Mechanism.client`), so
Parley's clients can log in to servers that ask for them (XOAUTH2 at Gmail and Microsoft 365, for example).
Parley's servers don't offer them: a CRAM-MD5 server needs every password in plain text, which the hashed
registries avoid, and an XOAUTH2 server needs something to issue and check tokens.

## How a protocol runs

`ParleyServer.setProcessorFactory` takes one `IProcessorFactory`. What the factory makes decides how
the protocol runs.

| | A processor on a thread of its own | An event processor |
|---|---|---|
| The processor is | any `IProcessor`, usually an `AbstractCommandProcessor` | one that is also a parley-core `HubProcessor`, usually an `AbstractEventProcessor` |
| Threads | one per session (virtual threads where Java has them) | none of its own: the hub calls it as things happen |
| The protocol is | a session loop: read a request, reply, repeat | `onMessage`, `onIdle`, `onClose` and so on, one call at a time per connection |
| Waiting | the thread waits, so code reads top to bottom | a call should not block for long |
| Fits | protocols that take turns (FTP, SMTP, POP3, IMAP) | protocols where both ends send at any time, many channels share one connection, or very many connections sit idle |

Protocol code written for `nio.INioHandler` and `nio.INioConnection` runs on the hub through
`server.HubNioConnection` (the SSH and NFS servers do this). `nio.IFrameDecoder` splits the input into
frames: `LineFrameDecoder`, `LengthFieldFrameDecoder`, `RawFrameDecoder`, or your own.

A client that needs events rather than a blocking `CommandClient` uses parley-core's `Hubs`.

A server is limited by its connections: it refuses a connection past `maxConnections` (1000 unless
you set it, 0 for no limit). Threads a protocol starts itself (a transfer, say) are not counted: bound
them where they are made.

How a protocol finds its commands is a second choice, separate from this one (command objects, as in
`parley-ftp`, or a switch in a handler, as in `parley-irc`): see [Command dispatch](docs/command-dispatch.md).

## What a server logs about a session

Every session has an ID, the server's name and a number (`Pop3Server-4127`). It is in front of
everything logged for the session, whichever object logs it, so one session can be followed through
a log by searching for its ID (parley-core's `LogContext`). The server also logs three lines at INFO
for every session, whatever the protocol:

```
[Pop3Server-4127] Connected from 203.0.113.9:51234
[Pop3Server-4127] Login failed for alice: wrong password for alice
[Pop3Server-4127] Login alice (password)
[Pop3Server-4127] Disconnected (client closed the connection) after 264ms
```

- A processor on a thread of its own has the ID set on that thread.
- An event processor has it set for each call and cleared afterwards: one thread serves many
  connections there.
- Work a protocol hands to a thread of its own doesn't carry the ID unless the task is wrapped:
  `executor.execute(LogContext.wrap(task))`.
- The disconnect line says why: `client quit` (the protocol's QUIT or LOGOUT), `idle`, `login time limit`, `server stopping`, `client closed the
  connection`, `connection lost`, `too many failed logins`, `TLS handshake failed`, or `session
  ended` when the protocol ended it. A protocol can give its own reason with
  `AbstractProcessor.setCloseReason`.
- `processor.getSession().getSessionId()` returns the ID.

## Upstream servers and fatal errors

`client.UpstreamHealth` is for a client that picks among several servers. Call `started()` before a
request and `succeeded(start)` or `failed(start)` after it. Each server keeps a smoothed response time
(a failure counts as a slow answer) and, after more than `maxTries` failures in a row, is held off for
`minHoldOff` ms, doubling up to `maxHoldOff`; any answer ends the hold-off. `timeoutFor(remaining)`
gives a timeout of about twice the response time. `UpstreamHealth.order(servers, health, rotation)`
sorts servers fastest first (untried ones first, so they get measured), and when every server is held
off, `soonest(servers, health)` plus `tryProbe()` lets one through at most once per `probeInterval`, so
recovery follows the servers, not the hold-off timer. The limits come from a `Policy`
(`UpstreamHealth.SimplePolicy` has setters).

`FatalErrorHandler.install(true)` in a server's `main()` logs any error that kills a thread and, on a
`VirtualMachineError`, stops the process at once (`Runtime.halt(1)`) for the supervisor (systemd,
launchd, a container runtime) to restart. `install(false)` only logs, for applications that embed a
server; `getThreadDeaths()` counts them.

## Locks for servers

Servers that share stores (several IMAP servers on one database, say) need locks that reach each other, and
threads of one server need to wait their turn for a mailbox or a queue entry. `us.bringardner.parley.net.lock`
provides both, on top of parley-files.

```java
Locks locks = Locks.open(LockOptions.sharing(Sharing.CLUSTER));   // one per JVM
LockDomain mail = locks.domain("mail", mailRoot);                // each store the servers use
StoreClaim claim = mail.claimStore("imap-1");                     // held while the server runs

try (NamedLock l = mail.lock("tony/INBOX", Mode.EXCLUSIVE, Duration.ofSeconds(5))) {
    ... read and change ...
    AtomicWrite.replace(index, l, out -> write(out));             // renamed into place only if still held
}
```

- **Among threads:** first come, first served, with a timeout (`LockTimeoutException`); shared locks admit any
  number of readers, and a writer that waits isn't overtaken by later readers. Reentrant by default, like
  `synchronized` (`request(name).reentrant(false)`, or `LockOptions.withReentrant(false)`, for locks that aren't).
  `Locks.lockAll` takes names in several domains in one order (domain, then name), so callers can't deadlock.
- **Domains:** each store is registered under a name, the same on every server. Lock names are relative to it,
  so servers that mount a store at different paths still agree. A resource on another store (a mounted archive,
  say) is a name in that store's domain.
- **Among servers:** `Sharing` says how many servers use a store: `OFF` (one; its claim keeps a second out),
  `HOST` (several on one machine) or `CLUSTER` (several anywhere). A server in this JVM gets the answer a server
  in another process would: with `OFF` a second one is refused, and sharing servers each claim with an id of
  their own. A *provider* keeps the locks between them:
  - `region`, the liberal one: the store's own locks (FileSource region locks on one file, a one-byte region per
    name). Fast, and a dead server's locks go with it, but only where the store's lock scope reaches every server.
  - `lease`, the conservative one: lease directories, which need only an atomic `mkdir`. Renewed every 10 s and
    taken over when unchanged for a whole lease (30 s), by one server at a time; each reading server has its own
    entry, so readers on several servers share a name. A holder stops trusting its lease a renew interval before
    it runs out (20 s), and never renews it after that, so a server that was paused (a long garbage collection, a
    machine asleep) finds its lock lost instead of renewing it while another server takes it over. Call
    `NamedLock.checkValid()` (or use `AtomicWrite`) before committing. `LockOptions.withLease(lease, renew)`:
    the renew interval is at most a third of the lease.
  - Any other, through `us.bringardner.parley.net.lock.spi.LockProvider`: found with `ServiceLoader` (by its id)
    or named by class.

  The provider comes from `LockOptions.withProvider(...)` or the `parley.net.lock.provider` system property;
  `auto` (the default) chooses from the store's capabilities (`FileSource.getCapabilities()`): `region` where the
  store's lock scope covers the sharing, else `lease`; a provider found with ServiceLoader that has a priority
  above zero comes first.

  | Store (capabilities) | OFF | HOST | CLUSTER |
  |---|---|---|---|
  | local disk (HOST scope) | region | region | lease |
  | PostgreSQL, MySQL (CLUSTER scope) | region | region | region |
  | FTP, SFTP, HSQLDB, memory (PROCESS scope) | lease | lease | lease |

  (With `OFF`, names are locked in the JVM only; the provider keeps the store claim.)
- **Two safety rules.** A provider whose locks wouldn't reach every server (`region` on a store whose scope is
  too narrow) is refused unless `LockOptions.withAllowUnsafe(true)` or `parley.net.lock.allowUnsafe=true`; one
  that can't work there at all is always refused (`LockSetupException`). And every server must keep a store's
  locks the same way: the provider is recorded in the store's `.parley-net-locks` (`provider-<id>`), and a server
  that would use another is refused, with what to do in the message.
- **A coordination store:** `LockOptions.withCoordinationStore(store)` keeps every domain's locks in one store
  every server reaches (a database, say), wherever the data is; the provider is chosen for that store.
- **File servers** (FTP, SFTP): `StoreLocks.get()` keeps this JVM's domains, one per served root, shared by every
  server here. `acquire(root, sharing)` / `release(d)` per server or session; a root inside one already registered
  uses its domain, so nested roots (FTP on `/srv`, SFTP on `/srv/tony`) lock a file under one name,
  `fileLockName(d, file)` (`file/` and its path from the domain's root); `acquireFor(file)` keeps the domain open
  while a file's lock is held. Servers elsewhere reach the same locks when they serve the same root. The lock
  directory is in the root, so servers keep clients out of it (`isLockFile(file)`).
  `NamedLock.closeFromAnyThread()` lets go of a lock whose work ended on another thread (an FTP data transfer).

## Running servers: as a service, alone or together

A server can run in its own process, share a process with other servers, or be run by an
application; nothing assumes the user or group it runs as (the service manager, or whoever starts
it, decides that).

- **Each server is written as if it were alone.** It is made from a configuration of its own and
  reads only that (and its classes' defaults), never the system properties or another server's
  settings, so nothing changes when it shares a process with other servers: two servers can have
  different values for the same name. parley-core's `BaseObject.setConfiguration` / `makeWith` give
  an object its settings (a server's processors and user registry read the same ones); an
  object with no configuration reads the system properties, as when it is alone in its JVM.
- **One process for one protocol's servers.** `ServerMain.run(name, args, configProperty,
  defaultFile, factory)` runs the servers a `main` makes (`ServerMain.service(server, name)` adapts
  any `AbstractNetServer`) until the process is stopped. Settings: the command line (`-Dname=value` or
  `name value`), the JVM's `-D` options, then the server's settings file (the one its `configFile`
  property names, else `CONF/parley-NAME.properties`), read as system properties. CONF is
  `ServerMain.confDir()`: `/etc/parley` (Windows `%ProgramData%\Parley`), or the folder of the file
  `PARLEY_CONF` names. It exits with 1 when the settings can't be read or a server can't start, and
  when the last running server stops by itself, so a service manager can restart it.
Running several servers of different protocols together, choosing which run, what they share (a
user registry given to each with `setUserRegistry`) and how a failure is handled, is an application's
job, not the framework's. For an example that does (providers found at run time, `parley.servers`,
JMX management, one server never stopping another), see parley-mail-admin.

## Configuration

| Setting | Default | Where |
|---|---|---|
| Server read time-out | 60 s | `socketTimeout` property or `setSocketTimeout(ms)`, 0 = none |
| Idle connections closed after | 24 h | `ParleyServer.setMaxIdleTime(ms)` or the `maxIdleTime` property (a duration, `30m`), 0 = never; the session says goodbye with `replyClosing(IDLE)`, and a session stuck in a command is closed |
| Maximum concurrent clients | 1000 | `setMaxConnections(n)` or the `maxConnections` property, 0 = no limit; `setServerBusyMessage("421 ...")` tells a refused client. A server without a limit can be run out of threads or memory by a flood of connections |
| Connections per client address | unlimited | `setMaxConnectionsPerClient(n)` or the `maxConnectionsPerClient` property |
| Client addresses allowed | everyone | `setAllowedClients("127.0.0.1 10.0.0.0/8")` or the `allowedClients` property; others are closed at once |
| Longest line a client may send | 64 KB | `setMaxLineLength(bytes)` or the `maxLineLength` property, 0 = no limit; a longer line ends the session (a protocol with its own decoder gives it `getMaxLineLength()`) |
| Socket buffers (SO_RCVBUF, SO_SNDBUF) | the OS's | `ParleyServer.setReceiveBufferSize(bytes)`, `setSendBufferSize(bytes)` or the `receiveBufferSize` and `sendBufferSize` properties |
| Longest line | 64 KiB | `Connection.setDefaultMaxLineLength(n)` or `setMaxLineLength(n)`, 0 = none |
| Client read time-out | 5 min | `client.setTimeout(ms)`, `Client.setDefaultReadTimeout(ms)`, or the `readTimeout` property (a duration, `5m`) |
| Client connect time-out | 30 s | `client.setConnectTimeout(ms)` or the `connectTimeout` property (a duration, `30s`) |
| TCP_NODELAY | on | `setTcpNoDelay(false)` on `ParleyServer` or `Client` |
| SO_REUSEADDR | on | `setReuseAddress(false)` or the `reuseAddress` property |
| Listen address | every address | `setBindAddr(address)` or the `bindAddress` property |
| Failed logins before the connection is closed | 3 | `setMaxLoginAttempts(n)` or the `maxLoginAttempts` property |
| Failed logins from one address, over all its connections, that ban it | 10 (0 = never) | `setLoginBanFailures(n)` or `loginBanFailures` |
| How long a failed login counts towards a ban | 10m | `setLoginBanWindow(ms)` or `loginBanWindow` |
| How long a banned address is refused | 15m | `setLoginBanTime(ms)` or `loginBanTime` |
| Log bans without refusing | false | `setLoginBanLogOnly(b)` or `loginBanLogOnly` |
| Wait before answering a refused login | 1 s | `setLoginFailureDelay(ms)` or the `loginFailureDelay` property (a duration, `1s`) |
| Time allowed to log in | 2m | `setLoginTimeLimit(ms)` or the `loginTimeLimit` property (a duration, `2m`) |
| Reply to a too-long line | `500 Line too long` | override `AbstractCommandProcessor.replyLineTooLong(max)` for the protocol's own reply; the session then ends |

Each property name in the table is read with the object's property prefix in front of it
(`propertyName(name)` in `parley-core`'s `BaseObject`): `<prefix>.<name>`, where the prefix is the name given
to `new ParleyServer(port, name)`, the one a Parley server sets (such as `parley.mail.pop3`), or else the fully
qualified class name. `getProperty` looks that full name up as a system property, then in class-named
`.properties` files on the class path.

## Private key files

`us.bringardner.parley.net.security.PrivateKeys` loads RSA and EC (P-256, P-384, P-521) private keys from PKCS#8 and traditional PEM files, encrypted or not, and from PKCS12 and JKS key stores, on any file system: `PrivateKeys.load(fileSource, passphrase)`. `PrivateKeys.writePrivateFile(fileSource, text)` creates a new file only its owner can read (on the local disk in one step: POSIX `rw-------`, or on Windows an ACL cut down to the owner; on another file system the file is created, its permissions set, and then written), and `PrivateKeys.exposure(fileSource)` says whether an existing key file can be read by its group or everyone (`null` when it is private), so a server can warn before using it.

## Building

```
mvn test      # unit and socket tests; coverage report in target/site/jacoco/index.html
mvn package   # jar, sources jar and javadoc jar
```

See [CHANGELOG.md](CHANGELOG.md) for changes, including upgrading from 0.1.x.
