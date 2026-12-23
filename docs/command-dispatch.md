# Command dispatch: command objects or a switch

When a request arrives, a server has to find the code that handles it. Parley's protocol
modules do this in two ways, and parley-net supports both. This page describes them, lists the
pros and cons of each, and points to a working example of each.

| | Command objects | A switch in a handler |
|---|---|---|
| Idea | one `ICommand` class per command, found by name in a registry | one handler method that switches on the command name and calls methods |
| parley-net types | `ICommand`, `ICommandFactory`, `AbstractCommandFactory`, `AbstractCommandProcessor` | `INioHandler` |
| Runs as | a processor on its own thread | a handler the hub calls for each frame |
| Example | `parley-ftp` | `parley-irc` |

The two choices are separate. How a protocol runs is decided in
[How a protocol runs](../README.md#how-a-protocol-runs); how it finds its commands is decided here. Today
the command factory is wired only into `AbstractCommandProcessor`, which reads on a
thread of its own. `ICommand.execute` takes an `ICommandProcessor`, so an `INioHandler` cannot run an
`ICommand` as it is and would need a command type of its own.

## Method 1: command objects

Each command is a class that extends `AbstractCommand` and holds its name, its help text, the
permission it needs and its `execute` method. A factory that extends `AbstractCommandFactory`
fills a registry (a map from the upper-cased name to the command object) once, in a static
block. For each request `AbstractCommandProcessor`:

1. takes the first token of the line and asks the factory for the command;
2. replies with an error when there is none (`unknownCommand()` lets a protocol supply its own);
3. checks `requiresAuthorization()` and `getPermission()` against the session's user;
4. calls `execute`.

The registry is shared by every session, so a command object must hold no state of its own: keep
it in the processor.

Example: `parley-ftp`.

- `FtpCommandFactory` registers about a hundred commands with `addCommand(new Cwd())` and similar
  calls, gives old names to a command with `alias(...)`, and lists extension commands in `Feat`
  so that FEAT can report them.
- `FtpCommand` adds the permissions the commands use, and `BaseCommand` holds code several
  commands share.
- Commands from a later RFC live in their own package (`rfc1639`, `rfc2228`, `rfc2428`). The
  RFC 959 core is in `commands`, and the commands from drafts are grouped by comments in the
  factory.

### Pros

1. A command is one class: its name, help, permission and code are together, and it is easy to
   find by class name and to unit-test alone.
2. Registration is data. A command can be added, replaced or given an alias with one call, and
   code outside the module can register one.
3. Authorization is enforced in one place for every command, so a new command cannot skip it.
4. One registry feeds HELP, FEAT and any listing of commands at run time.
5. Commands can be grouped in packages by the RFC that defines them, which makes a command easy
   to check against its specification and an optional feature easy to separate.
6. The same factory and processor serve every protocol of this kind (FTP, SMTP, POP3, IMAP).

### Cons

1. There are many small classes, so the module is larger to navigate than one `switch`.
2. The registry is a static map built in a static initializer. An exception thrown there shows up
   as `ExceptionInInitializerError` and then `NoClassDefFoundError`, which is hard to read.
3. A command can be added to the registry and left out of FEAT (or the reverse), and the compiler
   does not notice; a command that was never registered is simply "unknown".
4. Command objects are shared by all sessions, so state kept in a field leaks between users and
   is hard to reproduce.
5. Names are repeated as strings (`FTP.XCWD`), and nothing checks that every constant has a command.

## Method 2: a switch in a handler

The handler owns the connection state. For each frame it reads the command name, upper-cases it,
and runs one `switch` whose cases call methods, usually on helper classes grouped by function.
Checks that depend on the session (registered or not, restricted users) sit next to the switch.

Example: `parley-irc`.

- `ClientSession` implements `INioHandler`. Its `handle` method switches on the command: about
  forty cases call methods on `ChannelCommands`, `QueryCommands`, `OperatorCommands` and
  `ServiceCommands`.
- Three lists (`BEFORE_REGISTRATION`, `KNOWN`, `NOT_FOR_SERVICES`) say which commands are allowed
  before registration, which are known, and which a service may not use.
- `ServerLink.handle` has a second switch for the commands that arrive on a server-to-server link.

### Pros

1. All dispatch, and the checks around it, are in one place. One breakpoint sees every command.
2. There is no registry and no object per command, so no static state and no sharing between sessions.
3. Handlers use the session's fields directly, with no processor interface in between.
4. The compiler checks that each method exists.
5. It reads easily while the set of commands is small and fixed by the protocol.

### Cons

1. A new command means editing the switch and the right list. A missed list gives the wrong error
   (for example "unknown command" instead of "not registered") and only a client test shows it.
2. The set of commands is closed: other code cannot add one.
3. Permission, argument count and help are not part of a command, so each handler has to remember
   its own checks.
4. There is no single list of commands to build HELP or a capability reply from.
5. When a protocol has more than one switch (client and server link), they can drift apart.
6. The handler class grows with the protocol, and its methods are hard to test without a session.

## Run time

Neither costs enough to matter next to network, TLS and the command's own work; nothing here was
measured. The registry does one hash lookup on a synchronized map shared by all sessions, plus the
authorization check before each command. The switch does a string hash and compare with no lock;
a list check such as `contains` on a short list is a linear scan.

## Troubleshooting and maintenance

| | Command objects | Switch |
|---|---|---|
| Find the code for a command | open the class by name | search the `case`, then the method |
| See the whole flow | lookup, factory and processor are in three places | one method |
| Add a command | a class, its registration, and FEAT if it is an extension | a `case`, a method, the right list |
| Forgetting a step | the command is "unknown", with no compile error | the wrong error code for some sessions |
| List commands at run time | built in | write it by hand |
| Unit test | each command alone | needs a session |
| As the protocol grows | each command stays small | the handler gets longer |

## Choosing

1. Use command objects when a protocol has many commands, when commands are added by extensions
   or optional features, or when each should carry its own permission and help. This is also the
   natural home for grouping commands by RFC.
2. Use a switch when the protocol is small and fixed, when most of what a command does depends on
   the session's state, or when the protocol handles events and a handler is already the unit of
   work.
3. Either way, keep the lookup in one place, write the checks once, and keep a table from each
   command to the RFC (or other specification) that defines it, so the code can be checked
   against it.
