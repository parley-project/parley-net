# Changelog

## parley-net 2.0.0 (unreleased)

### Added (2026-12-30: suggested values reach an administration tool)

- `ServerManagerMBean.SettingInfo` carries a setting's `suggestedValue`. A manager and the tools that use it must be
  updated together.

### Changed (2026-12-28: a settings file is one server's own)
- A server no longer copies its settings file into a list every object sees. It gets the file's values through
  `loadSettings` (described settings) and `addOnSetting` (a deployment's own parts). A name that no description covers
  is not found by `getProperty`.

### Added (2026-12-28: settings of a deployment's own parts)
- `AbstractNetServer.addOnSetting(name)`: a setting of a part a deployment adds to a server, found in the environment,
  system properties, the handed configuration or the server's settings file.

### Added (2026-12-28: descriptions for settings that had none)
- Every server describes `protocol` and `algorithm` (TLS), and its `authenticationProvider` is also filled from the
  shared `parley.iam.registry`, so `loadSettings` finds all three in a settings file.

### Removed (2026-12-28: the old `listener.<name>.*` settings)
- `listener.<name>.optional`, `.maxConnections`, `.retryInterval` and `.requireTls` are no longer read. Give these in the
  port's record of the `listeners` setting: `required=false` (was `optional=true`), `maxConnections`, `retryInterval`
  and `requireTls`. A settings file that still has an old name is warned about, and the value is ignored.

### Changed (2026-12-28: the user registry gets its server's settings)

- A registry the server makes is given the server's own settings (its settings file and the values handed to it),
  so servers with different files have different registry settings. The environment and system properties still win.
  The caching registries (parley-iam, parley-iam-registry-caching) pass them on to the registry they wrap.

### Added (2026-12-27: a server's file values gathered in one set)
- The user registry class (`<prefix>.authenticationProvider`) is a described setting, with `setUserRegistryClassName`.
- **Starting a server no longer reads its settings.** `Server.loadSettings` does; the server manager and `ServerMain` call it. A program that creates and starts its own server calls it too if it wants the `configFile` file or the settings applied.
- **A server reads no default settings file.** It reads only the file its `configFile` setting names; servers that share settings include one file from each of theirs (`parley.include`). `getSettingsFileName`, `getSharedSettingsFileName`, `getSettingsFolder` and `setReadDefaultSettingsFiles` are deprecated, and `settingsFileRead` and `readSettingsFiles` are gone.
- **`AbstractNetServer.gatherFileSettings`** returns the values of the server's settings files without adding them to
  the settings every object sees. It reads the file `configFile` names and no default file.

### Changed (2026-12-27: AbstractNetServer reads the settings files)
- The reading of the settings files moved here from parley-core's `AbstractCoreServer`, and names the files of the
  settings folder with `FileSource`. The same files are read, in the same order.

### Changed (2026-12-27: managed servers read no default settings files)
- **A server the server manager runs** (in its own process or in a server VM) no longer reads `parley-<type>.properties`
  or `parley-mail.properties` from the settings folder. Settings it took from those files have to be set on the server.
  A file named by `configFile` is still read.

### Changed (2026-12-26: Java options are tried when they are saved)

- `ServerManager.setJavaSettings` runs the chosen Java with the options and `-version`, and saves nothing if Java does
  not start. A mistyped option, such as `-Xmx512m.`, is reported with what Java said.

### Changed (2026-12-26: public classes and methods are not final)

- `final` is gone from the public and protected classes and methods, so they can be overridden. Constructors that were
  private in those classes, and `LockName`'s, are `protected`. `StateMachine.allow` and `is` lose `@SafeVarargs`, which
  needs a final method, so code that calls them with generic types gets a compiler warning. An override of the login
  methods of `AbstractProcessor` and `NioConnection` must call `super`.

### Changed (2026-12-26: servers in the manager's process share its data store)

- When the data store is in a database, a server that runs in the manager's own process is handed its folder already
  open, instead of opening its address again. That is one connection object for all of them, and the database's tables
  are checked once. A server in its own VM, and other kinds of data store, are as before.

### Added (2026-12-24: what servers hand over to each other)

- **`server.AdminRequestProducer`** and **`ParleyServer.getAdminRequestProducer()`**: what a server has to hand over.
  **`server.AdminRequestConsumer`** and **`ParleyServer.getAdminRequestConsumer()`**: the labels of the requests it carries out,
  and carrying one out. Both are null unless a server overrides them. **`server.AdminRequest`** is one request: an id, a
  label, a sentence for a person and details as text.
- **`ServerManagerMBean.producedAdminRequests`, `consumedAdminRequestLabels` and `consumeAdminRequest`** reach them on a running set-up, also
  in a server VM (`ServerRunner` has the same three methods).

### Added (2026-12-23: a server can supply its own web page)

- **`server.WebInterface`** and **`ParleyServer.getWebInterface()`** (null unless a server overrides it): the page and
  the requests with which a web application can work with what a server serves, without knowing the server.
- **`ServerManagerMBean.webResource` and `webCall`** reach that page of a running set-up, also in a server VM
  (`ServerRunner` has the same two methods).

### Added (2026-12-23: servers in separate Java virtual machines)

- **A set-up can be given a VM name** (`ServerManagerMBean.setVmName`). Set-ups with the same name run together in a
  server VM, a child Java process the manager starts for the first of them and ends after the last; with no name a
  set-up runs in the manager, as before. Server VMs end when the manager ends. A server VM that dies leaves its set-ups
  FAILED and no others. `SetupInfo` has the name (`getVmName`).
- **`ServerRunner` and `DefaultServerRunner`** run servers; `ServerManager` calls a server VM's through JMX.
- **Which Java and which options** (`javaSettings`, `setJavaSettings`, `checkJava`): shared by every server VM, changed
  for one VM name, the VM name's options added after the shared ones. The default Java is the manager's. A chosen Java
  must be a Java installation under `parley.manager.javaFolders` (or the manager's own), outside the data store, and
  not too old. Options that can run programs or code are refused; `parley.manager.javaOptions` and
  `parley.manager.javaOptions.<VM name>` in `parley-manager.properties` may give any.
- The Javas installed in the usual places for the operating system are found without running them, listed with their versions, and may be chosen; more folders are listed in `parley.manager.javaFolders`.

### Added (2026-12-23: a server can be added by putting its jar in a folder)

- **`ServerManagerMain` loads plugin folders as it starts** (parley-core's `Plugins`, application name `manager`), so a
  server is found in `/usr/local/lib/parley/manager/plugins` (or the shared and user folders) as well as on the class
  path. Restart the process after adding a jar.

### Fixed (2026-12-23)

- **Closing a `ChannelHub` listener just as the hub's accept thread was starting could block the closing thread for
  good.** The close now goes to the accept thread from the moment it is started.
- **One server with a missing jar no longer ends a `ServerManager`.** A `LinkageError` (`NoClassDefFoundError`) as a
  server starts now marks that set-up FAILED with the class it lacks, as any other start failure does, and the
  others start.

### Removed (2026-12-22: `ParleyServer` is the only server)

- **`IConnectionFactory`** (2026-12-23): nothing implemented or called it.
- **The `frame` package** (`FrameDecoder`, `LineDecoder`, `LengthFieldDecoder`; 2026-12-23): nothing used it. The
  `nio` decoders are unchanged, and parley-io reads lines from a stream.
- **`server.BlockingServer`, `nio.NioServer`, `nio.NioClient`, `nio.NioListener` and `nio.INioHandlerFactory`.** Use
  `ParleyServer` (see the README, "How a protocol runs"); a client that needs events uses parley-core's `Hubs`.
  `nio.NioConnection` and `NioReactor` stay: the hub is made from them. Entries below that name the removed classes
  describe the time before.
- With them went what only they had: the settings `virtualThreads`, `frameTimeout`, `tlsShutdownTimeout`,
  `reactorCount`, `initialInputBuffer` and `maxInputBuffer`; `setServerGreeting` (override `sendGreeting`),
  `setConnectionFactory` (override `newConnection`), runtime values, and the server's `schedule` methods.
- `GOODBYE_WAIT_MS` is now `AbstractNetServer.GOODBYE_WAIT_MS`. `INioConnection.getServer()` returns null, and
  `INioConnection.getListener()` is gone.

### Added (2026-12-22: protocol code written for `INioConnection` can run on the hub)

- **`server.HubNioConnection`** presents a processor's hub connection as an `INioConnection`, and
  **`nio.FrameHubDecoder`** lets the hub read with an `IFrameDecoder`. SSH and NFS use both.
- `HubNioConnection` also serves a connection a client opened (a constructor with no processor).
- A hub connection's read buffer doubles, from 8 KB up to 64 KB, when reads fill it, so a busy connection reads in
  bigger pieces.
- A channel connection sends what `writeNoCopy` hands it without copying it, and `HubNioConnection.write` uses that.

### Added (2026-12-22: a `ParleyServer` can read and write its connections its own way)

- **`ParleyServer.newConnection(HubConnection, IProcessor)`** (protected) makes a processor's connection. By default it is
  the `HubLineConnection` it always was; a protocol that isn't framed in lines overrides it (the DAP server does).

### Added (2026-12-22: Require TLS can be set on each port of a `ParleyServer`)

- **A port of the `listeners` setting takes `requireTls=true|false`** (`ParleyListener.setRequireTls`, or the property `listener.<name>.requireTls`). Empty is the server's `requireTls`, which the server's own port always has. A port that requires TLS needs a usable key store.
- **`IProcessor.isRequireTls()` and `setRequireTls(boolean)`**: what the port the client came in on requires. A protocol asks the session, not the server. A class that implements `IProcessor` itself has to add both.

### Fixed (2026-12-22: a banned client gets the busy reply from `ParleyServer` too)

- **`ParleyServer` closed a banned address without a word.** It now sends `busyReply()` and closes, as `BlockingServer` and `NioServer` do.

### Fixed (2026-12-22: STARTTLS with a fast client)

- **A handshake could hang when the client's first TLS bytes arrived before the server had switched to TLS.** On a `ParleyServer` connection they were taken as clear text (now `ChannelConnection.startTls` hands an unread TLS handshake to TLS), and `NioConnection` could read them as clear text while another thread was starting TLS.

### Changed (2026-12-22: the login time limit of one session is waived on the session)

- **`SessionState.waiveLoginTimeLimit()`** (new, with `isLoginTimeLimitWaived()`): a session that shows it needs no login is not closed for not having logged in. `BlockingServer`, `ParleyServer` and `NioServer` all look when the limit runs out. `INioConnection.getSession()` (new) gives a non-blocking connection's session.
- **`BlockingServer.endLoginTimeLimit(IProcessor)` is removed.** Call `processor.getSession().waiveLoginTimeLimit()`.

### Changed (2026-12-22: one processor interface and one factory for `ParleyServer`)

- **`ParleyServer` takes only an `IProcessorFactory`** (`setProcessorFactory`, `getProcessorFactory`, and the `(int, IProcessorFactory)` constructor). A processor that is also a `HubProcessor` is given the connection's events; any other is started and reads its connection on its own thread. `getSessions()` returns the `IProcessor`s.
- **`AbstractEventProcessor`** (new): the base of an event processor. It has no thread, and keeps the session, the login and the close reason.
- **`IProcessor` is no longer `Runnable`** and no longer declares `isRunning`, `setName`, `getName`, `isDaemon` or `setDaemon`; it keeps `start()` and `stop()`. Processors that extend `AbstractProcessor` still have all of them.
- **`ParleyProcessorFactory` and `ParleySession` are removed.**
- **`new HubLineConnection(hub, false)`** leaves the hub's input stream alone until something reads from the connection.

### Fixed (2026-12-22: a stopping `ParleyServer` could drop its goodbye)

- A connection could be closed before the goodbye line had been sent. The server now waits for it to go out, within `BlockingServer.GOODBYE_WAIT_MS`.

### Added (2026-12-21: `ParleyServer` runs the processors `BlockingServer` runs)

- **`ParleyServer.setProcessorFactory(IProcessorFactory)`** (`getProcessorFactory()`): each connection is served by an `IProcessor` on a thread of its own, such as an `AbstractCommandProcessor` with its commands, unchanged. The server says goodbye (`replyClosing`) for the login time limit and when it stops, and for idle processors that don't check that themselves.
- **`HubLineConnection`**: an `IConnection` on a hub's connection, with `startTls`, the input throttle, compression, the read timeout and the line limit of `Connection`. It has no socket (`getSocket()` is null). A write waits while the peer is behind.
- **`IConnection.getRemoteAddress()`, `getLocalPort()`, `isClosed()`, `getInputStream()`, `getOutputStream()`** (defaults, from the socket). A processor or command that used `getSocket()` for one of these calls the method instead, and then works on either server.

### Changed (2026-12-21: a session's end reaches the server through `Server`)

- **`Server.sessionClosed(SessionState)` is the one way to tell a server a session is over**, whatever kind of server it is: it gives back what it held for the session (its place against the connection limits, its login timer) and logs the disconnect. It does nothing for a session it has already given back, so it may be called more than once. `Server` also has `getSSLContext()` and `isRequireTls()`.
- **`BlockingServer.removeClient(IProcessor)` is replaced by `sessionClosed(SessionState)`.** A `Connection` now has its `Server` (`setServer(Server)`) and its session (`setSession(SessionState)`); when it closes it tells the server once. Its TLS context is still `setContext(SecureBaseObject)`, which `Client` uses. `BlockingServer` sets both on the connections it accepts, so a session no longer waits for the periodic sweep to be given back. `NioServer` and `ParleyServer` close the session's connection.

### Removed (2026-12-21: session tasks)

- **`BlockingServer.startTask(IProcessor, BaseThread)`, `getTasks(IProcessor)` and `getTaskCount()` are gone**, with the per-session task sets behind them. Nothing in the framework started a session task: a protocol that starts a thread for a session stops it when the session ends (as the FTP transfer does in `sessionEnded()`), as it already does on `NioServer` and `ParleyServer`. The idle check no longer looks for a running task. `setTaskStopWait()` and `getTaskStopWait()` stay: they are how long a stopping server waits for its scheduled work (`schedule()`, `scheduleAtFixedRate()`).

### Added (2026-12-19: a server says whether its sessions must log in, and a session can end its login limit)

- **`loginRequired` is a setting of every server (`AbstractNetServer`), default true**, with `setLoginRequired(boolean)`; `isLoginRequired()` returns it and may still be overridden. When it is off the `loginTimeLimit` closes no session. It is read when a session starts, so changing it affects the sessions that start after.
- **`BlockingServer.endLoginTimeLimit(IProcessor)` ends the login time limit of one session**: its timer is cancelled and the session is no longer closed for not having logged in. A protocol that is used with and without a login (mail: a user logs in, a server delivering mail doesn't) leaves `loginRequired` on and calls it for the session that starts to deliver mail. It does nothing when the session has no timer. `NioServer` and `ParleyServer` have no such call.

### Added (2026-12-18: PrivateKeys, from parley-core, on FileSource)

- **`us.bringardner.parley.net.security.PrivateKeys`** reads RSA and EC private keys (PEM and key stores) and writes PKCS#8 PEM, as it did in parley-core; its file methods now take a `FileSource`: `load(FileSource, passphrase)`, `writePrivateFile(FileSource, text)` and `exposure(FileSource)`. On the local file system `writePrivateFile` still creates the file owner-only in one step (the one place that needs a `java.io.File`); on another file system it creates the file, sets its permissions to the owner's, writes the key, and removes the file if that fails. A file that is already there is a `FileAlreadyExistsException`. `exposure` reads the group and other read permissions through the file system and answers `null` where it has none.

### Added (2026-12-17: the manager is set up by its settings)

- **The manager needs two settings and runs nothing without them**: `parley.manager.dataStore` (a path or a file source address; the set-ups are kept in the `manager` folder of it, and a set-up's data in `manager/data/<id>`) and `parley.iam.registry` with its own settings (who may sign in). Both come from `-D` options or `parley-manager.properties`, and a registry's password may be written there like any other setting. Nothing is made implicitly: no folder, no default users file.
- **A manager that is not set up stays up and lets no one in.** Every sign-in is refused with `ServerManagerMain.NOT_SET_UP` and the missing setting named, so an administration page can show it (`ServerManagerMain.refusing(problem)`). A data store or registry that can't be used says why the same way.
- **`parley-manager add-administrator name@domain`** adds the first administrator, once, from the command line of the person who installs it: the same settings as the manager, a password asked for twice at the keyboard (not shown; one line of standard input where there is no keyboard; never on the command line), the user gets `admin`, and when the registry has no primary domain yet the user's domain becomes it. A users file that is not there yet is made, empty, with its folders; a user that already exists is refused and left as it is. A name without a domain is refused. `-Dsetting=value` may follow the name.
- **Only an administrator of the primary domain signs in to an administration page**: `signedInAs()`, `isPrimaryDomainAdministrator()` and `primaryDomain()` tell a caller who it is. The manager no longer makes users or chooses a registry; users and domains are the registry's own business.
- `ServerManagerMBean.getDataStore()`, `getRegistryType()` and `getRegistryValues()` (the registry's settings as it runs with them, never a secret) let a page tell whether its own settings are the ones the process runs with; `getStartedBy()` says whether it was started by the system or by the administration page (`-Dparley.manager.startedBy=admin`).
- The permission is the registry's own `admin` (`ServerManagerMBean.ADMIN_PERMISSION`), not a made-up `parley-admin`.
- `FileUserRegistry` describes its one setting and is listed as a `UserRegistry` service.

### Changed (2026-12-16: every server describes the data store)

- `AbstractNetServer.getSettingDescriptors()` now has the `dataStore` setting for every server, like any other setting, so an application can show and set it. A server that keeps no data in one starts without it. A server that added `dataStoreDescriptor()` itself no longer needs to (it would be listed twice): it was opt-in before.

### Added (2026-12-16: the manager says where a set-up's data can go)

- `ServerManagerMBean.getFolder()` is the full path of the process's own folder, and `dataFolder(id)` the path `<folder>/data/<id>`, where a set-up's data can go. An administrator that has no data store to give a server plugs this in, so nothing has to be made on the host first.
- `ServerManager.start` makes that folder when the set-up's data store setting is exactly that path. Any other data store is used as it is. The data folder is never taken away, not even when the set-up is deleted.

### Added (2026-12-16: ServerManager, a process that runs servers for an administrator)

- **`ServerManager`, `ServerManagerMBean` and `ServerManagerMain`** (package `us.bringardner.parley.net.server`, beside `ServerMain`). A *set-up* is one server of one type of server (the last part of its class name, found as `ParleyServer` services as parley-server-admin finds them), with a name, settings by full name, and on or off. The manager keeps each set-up in a folder (a `FileSource`, one `<id>.setup` file each), starts the ones that are on when the process starts, and offers, as an MXBean (`us.bringardner.parley:type=ServerManager`), plain data and calls: `serverTypes`, `describe`, `check`, `setups`, `setup`, `settings`, `create`, `change`, `delete`, `turnOn`, `turnOff`, `start`, `stop`, `restart`. A running server keeps its settings until it is restarted (`SetupInfo.isRestartNeeded`). Each start makes a new server, since a server's thread can't start twice. One set-up that can't start is FAILED with its error and the others run.
- **`ServerManagerMain`** runs it as a process: a JMX connector on the loopback address only (default port 9020, `parley.manager.jmxPort`), open only to a user who holds the permission `admin` in the user registry named by `parley.iam.registry`. Settings are `-D` options or `parley-manager.properties` in the settings folder; `parley.manager.dataStore` names where the data store is (see above).
- `ServerManagerMain` makes its JMX connector and binds it in its own registry by hand instead of through a `jndi:` address, so it runs on a trimmed Java runtime that has no `jdk.naming.rmi` (as the servers' runtime on mx1 is); every address it hands out is the loopback address. The address a client uses is unchanged.
- `ListenerInfo` can be rebuilt from JMX data (`@ConstructorProperties`), as the design in the Claude Doc "Parley Servers: Self-Description Design" (Q48) needs.

### Added (2026-12-16: ParleyServer describes its ports)

- **`ParleyServer` describes the `listeners` setting again, as a list of records** (parley-core `SettingType.RECORDS`), one record for each port, with the fields `name`, `port`, `address`, `secure`, `maxConnections`, `required` and `retryInterval`, so an application that asks a server for its settings gets a table of ports to show and edit (the label is "Ports"). The value is the one the server already reads (`name=tls,port=8883,secure=true;name=lan,port=2121`), and the older four-field form is still read. A value that is wrong is reported once.

### Added (2026-12-16: ports of a ParleyServer, named and removable)

- **`ParleyServer.removeListener(name)`** takes away a listener `addListener` added. Like `addListener` it works only while the
  server is stopped (`IllegalStateException` when it runs). The server's own listener, `main`, can't be removed
  (`IllegalArgumentException`). It returns false if the server has no added listener of that name. A port of the `listeners`
  setting is removed by changing the setting.
- **The `listeners` setting names its fields** (`ParleyServer` only): `name=tls,port=8883,secure=true;name=lan,port=2121,address=10.0.0.5,maxConnections=10,required=false,retryInterval=30s`.
  Ports are separated by `;`, fields by `,`. Only `name` and `port` are required; `address` defaults to all, `secure` to false,
  and `maxConnections`, `required` and `retryInterval` to what a listener has without them. **The older form
  (`name,port,address,secure,...`) is still read**: a value with an `=` is the named form, one without is the older form.

### Added (2026-12-15: a non-blocking server on more than one port)

- **Listeners** (`NioListener`, `NioServer.addListener`, the `listeners` setting): a `NioServer` can accept connections on
  more ports than its own, each with its own bind address and secure flag, so one server can serve a plain and a TLS
  port (or a localhost port and a public one). A listener only accepts: the handler, the limits, the login bans, the
  registry and the TLS settings (key store, protocols, client certificates) are the server's and shared by all of them.
  - **The server's own port is the listener `main`**, and `getPort`/`setPort`, `getBindAddr`, `isSecure` and `getLocalPort`
    are unchanged. A server with no added listener and no `listeners` setting does what it did before.
  - **`<prefix>.listeners=name,port,address,secure,...`**: groups of four values, e.g. `tls,8883,,true`. An empty address
    is all of the machine's addresses (as when no `bindAddress` is set). Names are letters, digits, `-` and `_`, unique,
    and not `main`. `addListener(name, port, address, secure)` does the same in code, before the server starts.
  - **A connection knows its listener**: `INioConnection.getListener()` (a default method, null for other
    implementations), so a protocol can treat the ports of one server differently by name.
  - **Start order and failure:** the own port opens first, then the others in the order given. Every listener is required
    unless `<prefix>.listener.<name>.optional=true` (or `setRequired(false)`): a required one that can't open stops the start,
    the ones that opened are closed in reverse order, and the error names the listener, its address and port, and the cause.
    An optional one is logged and is down while the server runs. The own listener is always required. After the start, a
    listener whose channel closes stops the server if it is required and goes down if it is optional; an accept error
    that leaves the channel open pauses that listener only, for `ACCEPT_ERROR_PAUSE`.
  - **An optional listener that is down is opened again.** One that could not open at start, or failed afterwards, is tried
    again every `<prefix>.listenerRetryInterval` (default 1 minute; `<prefix>.listener.<name>.retryInterval` for one
    listener; 0 = never), with no limit on the tries, by the accept thread. The first failure is an error in the log, the same
    failure again is debug, a different one is an error; when it opens, an info line says how long it was down. A listener
    on port 0 gets another port when it is opened again. Required listeners are not retried.
  - **Limits:** `maxConnections`, the per-address limits and the login bans are the server's, one set for all listeners.
    `<prefix>.listener.<name>.maxConnections` also limits one listener (0 = only the server's limit).
  - **Reporting:** `NioServer.getListeners()` and `getListenerInfo()` (name, address, port, secure, open, limit,
    connections). `AbstractNetServer.getListenerInfo()` (empty by default) and `ServerMain.Service.listeners()` (a default
    method, empty) report them; `Service.port()` and `getLocalPort()` still give the own port.
  - Only additions: no existing method, constructor, setting or default changed. `BlockingServer` is unchanged.

### Added (2026-12-14: input throttle for any server)

- **`setInputThrottle(penaltyMillis, limitMillis)`, `getInputPenalty()` and `getInputLimit()`** on `IConnection` (blocking)
  and `INioConnection` (non-blocking): a client that sends faster than the throttle allows is slowed, and nothing is lost
  (the flood control of RFC 2812 section 5.8). Each message costs `penalty`; a message may go while the cost already
  queued is no more than `limit`, so a quiet client may send `limit/penalty + 1` at once and then one for each penalty.
  A penalty of 0 or less turns it off (the default); a negative limit is refused. It counts messages, not bytes, and can
  be changed at any time (a held message is released at once when it is turned off).
  - **`InputThrottle`** (`net.server`, next to `LoginFailures`) is the arithmetic, with the clock given by the caller.
  - **Non-blocking:** `NioConnection` holds input on the reactor's timer; the one frame that must wait is kept, the others
    stay in the input buffer and then in TCP, so the peer is slowed by its own window. It is separate from the hold for a
    refused login, and the two can be in force together. Works inside TLS and with compression.
  - **Blocking:** `Connection.readLine()` sleeps until the line may go; an interrupt gives `InterruptedIOException`.
  - Default methods that throw `UnsupportedOperationException` (the getters return 0), so other implementations of the
    interfaces are unchanged.

### Added (2026-12-14: compression for any server)

- **`startCompression(Compression)` and `getCompression()`** on `IConnection` (blocking, implemented by `Connection`) and
  `INioConnection` (implemented by `NioConnection`): compress what is written and inflate what is read, from the call on
  (the COMPRESS command of IMAP, IRC's Z option). `Compression` is parley-io's, and only DEFLATE is a stream a connection can
  have. The server answers the command in the clear, then starts; bytes written before the call go out as they were.
  - **Non-blocking:** the connection owns both directions. Writes are compressed under the same lock that orders them (and
    then encrypted, if TLS is on); the decoder is replaced by `InflatingDecoder`, which feeds the old decoder the inflated
    bytes, so the handler gets the same frames. What is inflated and waits for the end of a frame is limited to the input
    buffer's size, so a peer cannot make the server inflate without end (a bomb closes the connection). The compressor's
    memory is freed when the connection closes. Both ends of the frame decoders are unchanged.
  - **Blocking:** `Connection` swaps its reader and writer to compressed streams, as it does for TLS; each flush is a sync
    flush. TLS cannot be started after compression (start TLS first), and the caller starts it when the peer will not
    send until it has the answer, since bytes already read ahead are not taken to be compressed.
  - Both are default methods that throw `UnsupportedOperationException`, so other implementations of the interfaces are
    unchanged.

### Changed (2026-12-13: a connection has two minutes to log in by default)

- **`loginTimeLimit` now defaults to 2 minutes (parley-core), where it was 0, no limit.** A connection nobody has logged in to
  in that time is closed. A deployment that relied on no limit sets `loginTimeLimit=0`. A protocol that needs no login is
  unaffected.

### Added (2026-12-12: a ban for an address with too many failed logins)

- **`LoginBans`, kept by every server (`AbstractNetServer`), counts failed logins per client address across connections.**
  `LoginFailures` still counts one connection's; this counts all of an address's (an IPv6 address as its /64). After
  `loginBanFailures` refusals (default 10) within `loginBanWindow` (10m) the address is banned for `loginBanTime` (15m): new
  connections get the server's busy line (`serverBusyMessage`) and are closed. A good login starts the count again but doesn't
  lift a ban. `loginBanFailures=0` turns it off; `loginBanLogOnly=true` logs the bans without refusing. Every protocol is covered
  because both `AbstractProcessor` and `NioConnection` report each login to `AbstractNetServer.recordLogin`. The counts are in
  memory, per server; a restart forgets them. New `Admission.BANNED`.

### Changed (2026-12-10: a server makes its registry from settings)

- **A registry is made with its no-argument constructor and then `initialize(propertyPrefix)`** (new default methods on
  parley-iam's `UserRegistry`; the prefix is optional and defaults to `parley.iam.registry`). `AbstractNetServer` reads the class
  from `<prefix>.authenticationProvider`, else from `parley.iam.registry`, when it starts, so a registry that is named and can't
  be made stops the server with the reason. A server with none still starts. The constructor that took an `AbstractNetServer`
  is no longer looked for, and `FileUserRegistry(AbstractNetServer)` and `PropertiesUserRegistry(AbstractNetServer)` are gone:
  use `new FileUserRegistry()` and `initialize(prefix)`.
- **The user file is named by `<prefix>.file`, else `parley.iam.registry.file`**; `<prefix>.userFile` and
  `FileUserRegistry.PROP_FILE_NAME` are gone (use `FileUserRegistry.PROPERTY_FILE`). `FileUserRegistry.initialize(String)` is the
  new `initialize(propertyPrefix)`.

### Changed (2026-12-10: FileUserRegistry is a UserRegistry that can be changed)

- **`PrincipalManager` and `PermissionManager` are gone from parley-iam; `FileUserRegistry` implements `UserRegistry`**, which now
  has `canModify(principal)` and `apply(principal, changes)`. A user who is on and holds `admin` may change the file; anyone else
  gets `false` and nothing is written. The file keeps grants to users about the whole server only, so there is no authority over one
  group alone. `createUser`, `createGroup`, `deletePrincipal`, `setAttribute`, `addMember`, `removeMember`, `setPassword`,
  `removePassword`, `setEnabled`, `grant`, `revoke` and `apply(PrincipalChanges)` stay as class methods that don't check who is asking.

### Changed (2026-12-09: ScramCredentials moved to parley-iam)

- **`ScramCredentials` is now `us.bringardner.parley.iam.ScramCredentials`** (it was `us.bringardner.parley.net.sasl.ScramCredentials`).
  It is plain data with `format()` and `parse(text)`, and parley-iam is where the other stored-secret types are, so a registry
  that lives outside parley-net can hand a protocol's check the same object `FileUserRegistry` does. Nothing else changes: change
  the import. `ServerSaslAuthenticator` and the SCRAM mechanisms work as before.

### Changed (2026-12-08: Server is an interface; a connection limit by default)

- **`Server` is now an interface and the class is `BlockingServer`.** `new Server(port, name)` becomes `new BlockingServer(port, name)`;
  a protocol that `extends Server` extends `BlockingServer`. `Server` is the contract both `BlockingServer` and `NioServer` meet
  (life cycle, settings, identity), with the narrower `ServerLimits`, `ServerSecurity` and `ServerStore` that `AbstractNetServer`
  implements. The two servers are not made to look alike beyond that: a protocol uses the one that suits it (README, "Choosing a server").
- **`maxConnections` is 1000 by default** (it was no limit), so a flood of connections can't run a server out of threads or memory.
  Set it to 0 for no limit. It comes through `AbstractCoreServer.getDefaultMaxConnections()` (parley-core), which stays 0 there;
  `AbstractNetServer.DEFAULT_NET_MAX_CONNECTIONS` is the value for these servers. `maxConnectionsPerClient` is still no limit.

### Added (2026-12-08)

- **`Server.getConnectionCount()`, `getConnectionList()` and `stop(long timeoutMillis)`**, with real behavior on `BlockingServer` and
  `NioServer`: how many connections there are, who they are (`ParleyConnection`), and a stop that says whether the server ended in time.
  `ServerMain` no longer asks which implementation it has.
- **`NioConnection.stopTls()`**: end TLS on a connection and go on in plain text (FTP's CCC).
- **`us.bringardner.parley.net.frame.FrameDecoder`**, with `LineDecoder` and `LengthFieldDecoder`: cut a stream that supports mark and
  reset into frames, for code that reads a stream. The byte buffer decoders of the `nio` package are unchanged.

### Fixed (2026-12-08)

- **`NioConnection`: a request in the same read as the peer's TLS close_notify is handled before the connection closes.** The close
  was queued ahead of the input, so the handler got the request on a connection that was already closing (`ClosedChannelException`).

### Changed (2026-12-06: APOP moved to parley-pop3)

- **`ApopDigest` and `ApopVerifier` are removed** from `us.bringardner.parley.net.server`: APOP is POP3's, so they are now `us.bringardner.parley.pop3.ApopDigest` and `ApopVerifier` in parley-pop3. `IBaseServer.checkApopLogin` and the `ProofVerifier` door are unchanged.

### Added (2026-12-02: telling a server how its store is shared)

- **`AbstractNetServer.setStoreSharing(Sharing)` / `getStoreSharing()`, `isStoreSharingTold()`, `setServerId(String)` / `getServerId()`
  and the `sharedStore` and `serverId` properties** (`PROPERTY_SHARED_STORE`, `PROPERTY_SERVER_ID`): only the application knows
  whether other servers use a server's store, so it tells the server, in code or in the setting. Not told, a server's sharing is
  `getDefaultStoreSharing()` (protected, `off`; the mail suite will say `host`), and its id is made of the host, its name and its
  port. `isStoreSharingRequired()` (protected, false) lets a protocol refuse to start until it is told. `storeSharingDescriptors()`
  gives the two settings to a server that keeps a store. `FtpServer` still has its own versions of these; it moves to these when
  it adopts the DataStore.

### Added (2026-12-02: the DataStore)

- **`AbstractNetServer.getDataStore()` / `setDataStore(FileSource)`, `getDataStoreLocation()` / `setDataStoreLocation(String)`,
  `getDataStoreError()` and the `dataStore` property** (`PROPERTY_DATA_STORE`): the directory where a server keeps its data, on any
  file system. The property is one string, a `filesource:` URL or a path on the default file system, made into a `FileSource`
  when the server prepares to start. A FileSource given by code wins over text, and text over the property. This class makes it
  but doesn't require it; a server that needs one checks it (`AbstractMailServer` will, for the mail suite). A value that is set but can't
  be opened stops the start (`prepareToStart` reports it) and is also in `getDataStoreError()`; a URL's query (connection settings, secrets) is never in the
  message or in `getDataStoreLocation()`. A server that keeps data adds `dataStoreDescriptor()` to its settings.
  `<server>.dataStore` is in `settings.list`.
  A server with fallback prefixes (an `ftps` server's `parley.ftp`) reads `dataStore` and `sharedStore` the way it reads other shared settings.

### Added (2026-12-02: a protocol's own default idle time)

- **`AbstractNetServer.getDefaultMaxIdleTime()`** (protected; 24 hours unless overridden): what `maxIdleTime` is when it is not set, and the
  default its descriptor shows. POP3 (10 minutes) and IMAP (30) override it, in place of their own `autologout` setting.

### Changed (2026-12-02: the longest line is a server setting)

- **`AbstractNetServer.getMaxLineLength()` / `setMaxLineLength(int)` and the `maxLineLength` property** (bytes, default 64 KB,
  0 = no limit, an advanced setting in `getSettingDescriptors()`). `Server` gives it to every connection it accepts; a `NioServer`
  protocol passes it to the `LineFrameDecoder` its decoder factory makes. `Connection.getDefaultMaxLineLength()` /
  `setDefaultMaxLineLength(int)` (JVM-wide) are removed; `Connection.setMaxLineLength(int)` still sets one connection's.

### Added (2026-12-01: a server prints the Parley jars it runs)

- **`ServerMain` prints every Parley jar on the class path, each with the commit and project version it was built from, when a
  server starts, and `--version` (or `-version`) prints the same and stops without starting anything.** It comes from `BuildInfo`
  in parley-core, so it covers every server that starts through `ServerMain.run` (SMTP, POP3, IMAP, FTP, NFS, SSH, DNS) and the
  admin's launcher. A module that is on the class path twice has the jar it came from after its line. `ServerMain.printVersion(name, args)`
  is public for a program that has its own `main`.

### Changed (2026-11-27: a closed socket is not an error)

- **`Connection` logs "Not setting SoTimeout" at DEBUG, not an ERROR with a stack trace, when the socket is already closed**
  (the client left, or the server is stopping). Any other failure to set the timeout is still an error.

### Fixed (2026-11-23: a failed TLS handshake that the JDK reports as a plain SSLException)

- **`Connection.negotiateSecureSocket` throws every failure of the handshake as an `SSLHandshakeException`.**
  The JDK reports some failed handshakes as a plain `SSLException`, for example a client that offers no
  signature algorithm an RSA key can use ("(internal_error) No supported signature algorithm for RSA key").
  `AbstractCommandProcessor.isTlsHandshakeFailure` did not know it for the client's failed handshake, so the
  SMTP, IMAP, POP3 and FTP servers logged an ERROR with a stack trace and answered on a connection that was
  already gone. They now end the session and log the one INFO line they log for any failed handshake. The
  original exception is the cause. Failures after the handshake are not changed.

### Changed (2026-11-21: threads from Parley, D96)

- `LeaseLockService`'s renewal thread and `ServerMain`'s shutdown hook are made with parley-core's `NamedExecutors`,
  not `new Thread`. Names and daemon behavior are kept (the shutdown hook thread is now a daemon, which a hook may be).

### Fixed (2026-11-16: server-wide grants on a resource)

- **`FileUserRegistry` answers a check about a resource from the user's permissions.** The permissions
  in the file are about the whole server, and a permission held on the server as a whole holds on every
  resource of it (as in `BasicUserRegistry`, and now stated in `UserRegistry.checkPermission`). Before,
  a check with a resource was denied whatever the user held, so a grant could be kept and never used.
  `findPermissions` gives the same permissions with or without a resource.

### Fixed (2026-11-15: NioServer and NioClient review)

- **An accept error no longer stops `NioServer`.** A failed `accept()` (too many open files, say) ended
  the server; now it is logged and the server stops accepting for `NioServer.ACCEPT_ERROR_PAUSE` (1000 ms)
  and then goes on, as `Server` does. The connections waiting in the backlog are accepted after the pause.
  Only a closed server channel ends the server, and `stop()` doesn't wait for a pause to end.
- **The `tcpNoDelay` property is read again by `Server` and `NioServer`.** Their default of true replaced
  parley-core's property lookup, so `name.tcpNoDelay=false` did nothing. Now a value set with
  `setTcpNoDelay()` wins, else the property, else true.
- **`NioClient.close()` waits for its connections to close** (up to `NioClient.CLOSE_TIMEOUT`, 5000 ms):
  when it returns the sockets are closed and `onClose` has run (unless handlers run on an executor).
  Called from a handler on the client's reactor thread it returns at once.
- **`NioClient.connect(host, port, handler)` doesn't look up the host name on the caller's thread.**
  An unresolved address is looked up on a thread of the client's (ended by `close()`), so `connect`
  returns at once and a handler can connect from the reactor thread without holding it up. A host
  that can't be found fails the future with `UnknownHostException`; the connect timeout counts the
  lookup. A failing decoder factory fails the future instead of throwing, and a connect that fails
  at once closes its connection.
- **`NioClient` replaces a reactor whose thread ended on an error**; before, every later connect
  waited on it until the connect timeout (forever with no timeout).
- **The `NioClient.connect` Javadoc gives the right order**: the future completes after the
  handler's `onConnect` has run (or been handed to the handler executor), not just before it.
- **`NioServer`'s login timer holds only the connection's ID**, so a connection that closes before
  the `loginTimeLimit` can be garbage collected at once instead of after the limit.
- **A `NioServer` that can't start closes the user registry it made** from the provider setting,
  as a stop does.
- `NioServer`'s settings are `volatile`, so a setter called on another thread is seen by the server
  thread.

### Added (2026-11-15: NioServer properties)

- **`NioServer` reads six more properties** under its prefix: `maxIdleTime` (a duration, default
  `24h`), `reactorCount` (default: the processors, 1 to 4), `initialInputBuffer` and `maxInputBuffer`
  (bytes, default 8 KiB and 1 MiB), `receiveBufferSize` and `sendBufferSize` (bytes, default the OS's).
  As with `frameTimeout`, a value set in code wins, else the property (read the first time it's needed),
  else the default. They're in parley-net's settings list, so the start-up check knows them.
- **`Server` reads the `maxIdleTime` property** (the same name as `NioServer`'s) for
  `getMaxIdleConnection()`, and **both servers read `reuseAddress`** (default true), each in the same
  way: a value set in code wins, else the property, else the default. `IBaseServer.PROPERTY_MAX_IDLE_TIME`
  and `PROPERTY_REUSE_ADDRESS` name them. An idle limit of 0 now means never in `Server`'s admin check
  too, as it already did in the session loop.

### Removed (2026-11-15: one connection limit)

- **`Server.setMaxClients()`, `getMaxClients()` and `DEFAULT_MAX_CLIENTS`.** `Server` now limits its
  sessions with parley-core's `maxConnections` (`setMaxConnections(n)` or the `maxConnections`
  property), as `NioServer` does. Before, `Server` ignored `maxConnections`, so the property did
  nothing on a thread-per-connection server.

### Added (2026-11-11: session IDs in the log, To-Do 19.7)

- **Every session has an ID**, the server's name and a number (`Pop3Server-4127`), in front of
  everything logged for it, whichever object logs it (parley-core's `LogContext`). `Server` sets it
  on the session's thread and on the tasks the session starts (`startTask`); the NIO server sets it
  for each call into a connection's handler and clears it afterwards. `Server.getSessionId(IProcessor)`
  and `NioConnection.getSessionId()` return it.
- **Three standard lines at INFO for every protocol** (`SessionLog` has their words): `Connected from
  203.0.113.9:51234`, `Login alice (password)` or `Login failed for alice: the reason` (`Login
  refused: the reason` for `refuseLogin`), and `Disconnected (the reason) after 264ms`. A user name a
  client sent is logged without control characters.
- **`AbstractProcessor.setCloseReason(String)`** and `getCloseReason()`: a protocol can say why its
  session ends, for the disconnect line (its QUIT command says `client quit`); the session loop says so for an idle session, a
  closed or lost connection, a failed TLS handshake, too many failed logins and a line that is too long.

### Changed (2026-11-10: logging through System.Logger, To-Do 19.5)

- **Logging through `System.Logger`** (parley-core): `Server.getDefaultLogLevel()` and
  `setDefaultLogLevel()` are removed, and with them the NONE level that `Server`, `Connection`,
  `AbstractProcessor` and the Nio classes set on their (shared) loggers when made, which left the
  servers silent whatever `parley.log.level` said. Servers now follow `parley.log.level` or the
  installed `System.Logger`; `setLogLevel` sets one object's level (a server copies its own to the
  connections and processors it makes). `lock.AtomicWrite` logs through a `LogHelper`.

### Changed (2026-11-08: logging through ILogger, To-Do 19.1 and 19.2)

- **Logging goes through parley-core's ILogger**: `LeaseLockService`, `RegionLockService` and `StoreLocks`
  are `BaseObject`s now, and `AtomicWrite` logs through `BaseObject.findLogger`. None uses
  java.util.logging directly any more.

### Changed (2026-11-08: FileSource in place of java.io.File, To-Do 18)

- **parley-net's files are FileSources** (needs parley-files' `FileSource.of`): `FileUserRegistry.initialize(FileSource)`
  and `getSourceFile()`, `PropertiesDomainList(FileSource, String)` and `getFile()`, and `ServerMain.confDir()` take or
  return a FileSource in place of `java.io.File`, with no `File` overloads. Callers resolve the file themselves
  (`FileSource.of(path)`, or their own factory's `resolve`). A setting naming a file (`userFile`, a domain list's `file`,
  `parley.net.client.trustFile`, a server's configFile) may now be a `filesource:` URL; a plain path is on the default
  file system.
- **`ServerMain`**: a `parley.files.defaultFactory` on the command line is set before CONF and the settings file are
  found, so they are on that file system; a settings file can't choose the file system it is read from (give it as a
  `filesource:` URL instead). CONF is on the default file system.
- **Writing the user file and the approved certificates** goes through a uniquely named temp file next to it, renamed
  over it with `renameTo(dest, true)`: one step where the file system's `getCapabilities().atomicReplace()` says so;
  elsewhere the file is missing for a moment, and a user file reload then keeps the users read before. The user
  file's owner, group and other permissions and its group are copied with FileSource's bits (skipped, with a log
  line, where the file system can't), on Windows too.

### Removed (2026-11-08: no CRAM-MD5 or XOAUTH2 server, design Q10)

- **CRAM-MD5 and XOAUTH2 are client sides only.** `CramMd5Mechanism` and `XOAuth2Mechanism` no longer implement
  `ISaslMechanism` (their constructors and `newServer` are gone); `client(...)` stays, so Parley's clients still log in
  to servers that ask for them. No Parley server offered either: `ServerSaslAuthenticator` served neither. A CRAM-MD5
  server needs every password in plain text, and an XOAUTH2 server needs something to issue and check tokens; it
  can come back built on parley-iam's `TokenCredential`, checked by a registry.
- **`ISaslAuthenticator.getPassword(user)` and `checkBearerToken(user, token)`** removed; only those two mechanisms
  used them.
- **`SaslMechanisms.standard()`** replaces `standard(String host)` (the host was for CRAM-MD5's challenges) and lists
  SCRAM-SHA-256, SCRAM-SHA-1, PLAIN and LOGIN.

### Added (2026-11-07: line ends in LineFrameDecoder)

- **`LineFrameDecoder(maxLineLength, lineEnd, skipEmptyLines, truncateLongLines)`**: a line ends in LF (a CR before it
  dropped, the default as before), CR LF only, or any of CR, LF and CR LF (`LineFrameDecoder.LineEnd`); empty lines
  can be skipped; and a line over the limit can be cut (never inside a UTF-8 character, the rest of the line
  dropped) instead of throwing `LineTooLongException`. The existing constructors behave as before.

### Changed (2026-11-07: the login session)

- **`ILoginSession` is renamed `LoginSession`** (the interfaces' naming rule: the plain role name, no `I` prefix).
- **`LoginSession.isTooManyLoginFailures()` and `LoginSession.getServer()`**: a protocol asks the session whether it
  has had too many refused logins, and which server it belongs to (an `IBaseServer`; `IProcessor` gives an
  `IServer` and `INioConnection` a `NioServer`), without reaching for `NioConnection` or `AbstractProcessor`.

### Changed (2026-11-06: change sets)

- **`FileUserRegistry.apply(PrincipalChanges)`** (parley-iam's `PrincipalManager`) makes every step of a change set
  or none, in one rewrite of the user file; when a step fails the file isn't written.

### Changed (2026-11-06: grants managed through parley-iam)

- **`FileUserRegistry` is a parley-iam `PermissionManager`**: `grant`, `revoke` and `findGrants` for a user's
  permissions field (names ignore case). It keeps grants to users about the whole server only (`supportsGrant`);
  a grant to a group or about one resource is refused.

### Changed (2026-11-06: users and groups found and managed through parley-iam)

- **`FileUserRegistry` finds groups both ways**: `findGroups(principal)` (now parley-iam's `UserRegistry` method) and
  the new `findMembers(group)`.
- **`FileUserRegistry` is a parley-iam `PrincipalManager`**: users and groups are created, changed and deleted, members
  added and removed, passwords set and removed and users turned off and on, by rewriting the user file it was read
  from (through a temporary file, keeping its other lines, comments, permissions and group). New in the file: a
  `group: <name>` line (`GROUP_LINE_PREFIX`) keeps a group with no members, and its attributes after a comma;
  `enabled=false` (`PARAMETER_ENABLED`) turns a user off. Only users can be members (groups don't nest in this file).
- **An empty password field means no password** (it used to be an empty plain text password). SCRAM is offered when
  every user who can log in with a password can use it (users with no password, or turned off, don't count).

### Changed (2026-11-06: the authorization rules of the parley-iam design)

- **The registry answers the permission check** (rule 5): `checkPermission` asks `UserRegistry.checkPermission`.
  Removed: `IBaseServer.getAuthorizer` / `setAuthorizer` (and parley-iam's `Authorizer`, `BasicAuthorizer` and
  `BuiltInGroups`). `FileUserRegistry.findGroups` and `findPermissions` are its own methods now.
- **No registry is an error** (rule 9): `authenticate`, `probe` and `checkPermission` throw
  `IllegalStateException` naming the `authenticationProvider` setting instead of answering UNSUPPORTED or DENIED.
- **UNAVAILABLE isn't "not authorized"** (rule 6): `AbstractCommandProcessor` answers it with
  `replyPermissionUnavailable` (default a 400); a denial goes to `replyNotAuthorized`.
- **Login limits applied by the framework** (rule 8): every login through a session's `authenticate` is counted
  per connection (`LoginFailures`); a refusal is answered after `loginFailureDelay`, and after `maxLoginAttempts`
  the connection is closed after the reply (`replyTooManyLoginFailures`, `INioHandler.onTooManyLoginFailures`).
  The non-blocking server holds the reply instead of sleeping (`NioReactor.schedule`) and now applies
  `loginTimeLimit`. Removed: `AbstractCommandProcessor.loginFailedDelay()`.
- **One door for logging in** (rule 1): a session's `getRequester`, `getPrincipal`, `authenticate` and `logout`
  are final.

### Changed (2026-11-05: users, logins and permissions come from parley-iam)

- **parley-net uses parley-iam** for who users are and what they may do. Removed: `IAccessControlList`,
  `IPrincipal`, `IPermission`, `Permission`, `AbstractPrincipal`, `ImmutablePrincipal`,
  `AccessControlUnavailableException` (use parley-iam's `UserRegistryUnavailableException`), and the server
  methods `authenticate(String, byte[])`, `checkLogin`, `checkApopLogin`, `getVerifiedPrincipal`, `isAuthorized`,
  `getAccessControl` and `setAccessControl`.
- **`IBaseServer`**: `getUserRegistry` / `setUserRegistry` (same ownership as before: a registry the server made
  from `authenticationProvider` is closed when it stops; one given to it is the caller's), `authenticate(Credential)`, `probe(Credential)`,
  `makeUpStoredCredential` and `checkPermission(Requester, ParleyPermission, ProtectedResource)`. The setting
  `authenticationProvider` keeps its name and now names a `UserRegistry` class, made with its `IBaseServer`
  constructor when it has one.
- **Sessions** (`IProcessor`, `INioConnection`, both a `LoginSession`): `getRequester`, `getPrincipal`,
  `authenticate(Credential)` (the only way a session logs in; `setPrincipal` is gone), `logout` and
  `checkPermission`. `ICommand.getPermission()` returns a `ParleyPermission`.
- **`FileBasedAcl` is `FileUserRegistry`, `PropertyAuthenticator` is `PropertiesUserRegistry`**: the same user file
  and settings. Ids are `user:<name>` and `group:<name>`. Permission names now ignore case (`ADMIN` is `admin`).
- **`ServerSaslAuthenticator(server, session)`** logs the session in; `(server, requester)` only reports.
  `verified(user)` returns an `AuthenticationResult`; `getResult()` replaces `getPrincipal()`.
- Added `ApopVerifier`, and `ScramMechanism.getStoredType`, `forStoredType` and `madeUpCredentials`.


### Changed (2026-11-03: ServerContext leaves the framework, To-Do 15.3)

- **`ServerContext` moved to parley-mail-admin** with the launcher (what servers share is the application's choice),
  without `making` / `getServerIdBeingMade`. The JMX domain of Parley's beans is `IBaseServer.JMX_DOMAIN`.

### Changed (2026-11-03: the launcher moved to parley-mail-admin)

- **The multi-server launcher is no longer in the framework**: `ServerLauncher`, `ServerProvider`, `LaunchSettings`,
  `ParleyServerMBean`, `ParleyLauncherMBean`, `ServerMain.main` and `ServerMain.launch` moved to parley-mail-admin
  (`us.bringardner.parley.mail.admin.server`, with the multi-server main as `LauncherMain`), the application that
  decides which servers run together and how a failure is handled. `parley.servers` and `parley.servers.configFile`
  are its settings now. parley-net keeps the one-process runner (`ServerMain.run`, `service`, `configure`,
  `confDir`), `ServerContext` (what servers made together share, and their JMX beans), `ParleyConnection` and
  `KnownSettings`.

### Added (2026-11-02: To-Do 3.6)

- **`ServerContext.making(serverId, make)` and `getServerIdBeingMade()`**: the launcher makes each server knowing its
  id, so a server can name its own beans with it (the mail servers' `MailStore` bean).

### Changed (2026-11-02: closing an access control list, To-Do 3.3)

- **`IAccessControlList` is `Closeable`**: `close()` lets go of what a list holds (a database's connections, say);
  the default does nothing. Whoever made a list closes it: `Server` and `NioServer` close the list they made from the
  `authenticationProvider` setting when they stop (and make a new one at the next start), and when it is replaced
  with `setAccessControl`; a list given with `setAccessControl` is the caller's and isn't closed. A list the
  launcher's servers share (`ServerContext.shared`) is closed with the context.

### Changed (2026-11-02: IPrincipal split, To-Do 3.2, and groups for mailbox ACLs, To-Do 3.4)

- **`IPrincipal` is the user's identity only** (name, permissions, parameters, state) and gains `getGroups()`.
  `authenticate`, `getCredentials` and `setCredentials` are gone: the access control list checks secrets, so they
  never leave it. `IAccessControlList.verifyPassword(user, credentials)` (every list implements it),
  `supportsApop()` and `verifyApop(user, timestamp, digest)` (RFC 1939 APOP; lists with plain text passwords use
  `ApopDigest.matches`). `IBaseServer.checkApopLogin(user, timestamp, digest)`. `AbstractPrincipal.addGroup`/`setGroups`.
- **`FileBasedAcl` groups**: the parameter `groups=` lists a user's groups, separated by `;`
  (`groups=sales@bringardner.us;support@bringardner.us`); it is not kept as a parameter.
- **`SaslPrep` moved here** (`us.bringardner.parley.net.sasl.SaslPrep`) from parley-mail.

### Changed (2026-11-02: durations and the trusted-certificates file, To-Do 2.19)

- **Times are durations** (parley-core's `30s`, `5m`; a bare number is ms): a server's `frameTimeout`, a client's
  `readTimeout` and `connectTimeout`, and the access control list's `parley.net.acl.hashWait` (was `hashWaitMs`)
  and `parley.net.acl.reloadInterval` (was `reloadSeconds`, in seconds).
- **Approved server certificates are kept in `~/.parley/trusted-certificates`**, or the file the new system
  property `parley.net.client.trustFile` names. 1.x's `~/.bjlTructed` is not read: servers are approved again.

### Changed (2026-11-01: parley.servers says which servers run, To-Do 2.12)

- **A listed server that can't run with its settings is skipped with a warning**: `ServerProvider.unavailable(configuration)`
  says why (a server with implicit TLS and no key store, say); the launcher starts the others and shows the server as
  OFF with that reason (its bean's `error`), and `start` refuses it with the reason. It was a failure that stopped every
  server, unless the provider turned the server off. `ServerProvider.warnings(configuration)`: messages printed when a
  server starts (a setting that is no longer read).
- **`parley.servers` is read again on a reload** when it comes from the launcher's settings file
  (`ServerLauncher.setServerList`, set by `ServerMain`): a server added to the list is known (its bean registered) and
  can be started; one taken out of it keeps running until it is stopped, then is OFF ("Not listed in parley.servers").
  A list given with `-D` or on the command line stays as it is. A reload also turns a stopped server OFF, or back to
  STOPPED, as its settings are now.

### Changed (2026-10-26: each server alone, shared assets carry their own settings)

- **Each server is made from a configuration of its own** (needs a configuration change for code that read a
  server's settings from the system properties after a launcher started it). `LaunchSettings.configuration(id)`
  builds it from the launcher's file, the server's shared and own files, the JVM's `-D` and the command line; the
  launcher no longer sets the system properties (except for a provider written before configurations).
  `ServerProvider.usesConfiguration()`, `enabled(Properties)` and `create(context, Properties)`; a server's
  processors and access control list read its configuration. `ServerLauncher.getConfiguration(id)`.
- **A store claim gets the answer another process would**: with sharing off, a second server of the same JVM is
  refused too (it used to share the first one's claim), and sharing servers of one JVM each need their own id.
  `StoreLocks.serverIdOf(configured, name, port)`.

### Added

- **A warning for each setting nothing will read** (To-Do 2.16), when the launcher reads its settings
  (at start-up and on every reload) and in `ServerMain.configure` (a server's own `main`): a `parley.*`
  name no module on the class path lists (a typo: every name is looked up exactly, so it silently gives
  the default), or a 1.x name (`JPop3.*`, `Pop3Server.*`, `FileSource.*`), with its new name when a list
  knows it. One line on System.err per name, naming the file, `-D` or command line it came from; the
  servers start as they would. `KnownSettings` reads every module's `META-INF/parley/settings.list`
  (names, `{a,b}`, `*`, `**`, `prefix`, `<server>.NAME` under every server's prefix, `renamed OLD NEW`);
  `KnownSettings.settingConstants` and `RecordingProperties` let each module's test check its list is
  complete; `LaunchSettings.sources()`.
- **Servers alone or together, managed with JMX.** `ServerProvider` (found at run time with `ServiceLoader`,
  plugins included) offers a server by id; `ServerLauncher` runs any set of them in one JVM with a shared
  `ServerContext`, and registers a `ParleyServerMBean` per server (state, port, connections and who they are
  (`getConnectionList()`, `ParleyConnection`: client, user, TLS), start, stop, restart; registered as an
  MXBean, so JConsole and clients without parley-net read every attribute) and a `ParleyLauncherMBean` (startAll, stopAll, reloadSettings, shutdown) under
  `us.bringardner.parley`. `ServerMain.main` runs the servers `parley.servers` lists (command line, `-D`, or
  `CONF/parley-servers.properties`); `ServerMain.launch(name, args, ids...)` is a server's own `main`.
  `LaunchSettings` reads each server's shared settings files (such as `parley-mail.properties`), then its own;
  the JVM's `-D` wins over the files and the command line over both. A server stopped with JMX doesn't end the
  process; the last one stopping by itself exits with 1. The beans' operations (start, stop, restart, startAll, stopAll, reloadSettings, shutdown) run on a thread of the launcher's own, so a server started by an authenticated JMX client doesn't make its threads in the client's security context (which on JDK 21 failed as they were made: "Recursive update" in Subject's ResourcesMgr). `ServerMain.Service.connections()` (default 0) and `connectionList()` (default empty; `ServerMain.service` gives both for thread-per-connection and NIO servers). `ServerProvider.enabled()`: a server its settings turn off is skipped (state OFF); with every one
  off the process says there is nothing to run and exits with 1.
- **`FileBasedAcl` reads its file again when it changes** (checked at most every `parley.net.acl.reloadSeconds`,
  default 15); a file that can't be read keeps the users it had. `FileBasedAcl.initialize(File)` reads a file
  without a property naming it.
- **`ServerMain.run`: a server's `main` as a service** (systemd, launchd, a Windows service), shared by every
  Parley server: settings from the command line and the settings file (the one the server's `configFile`
  property names, else `parley-NAME.properties` in Parley's administrator folder: `/etc/parley`,
  `%ProgramData%\Parley`, or `$PARLEY_CONF`'s folder; `ServerMain.confDir()`); each server started and
  waited for, the process exiting with 1 when one can't start; the servers stopped when the process is
  stopped (SIGTERM). `ServerMain.service(IBaseServer, name)` adapts any Parley server; `ServerMain.Service` is
  for anything else. The process also exits with 1 when every server stops by itself (not because it was
  stopped), so a service manager can restart it. Values of settings named like passwords or secrets are never
  printed. The settings file is read as UTF-8 (as ISO-8859-1 when it isn't valid UTF-8).
- **`IBaseServer`: what every Parley server is**, thread-per-connection (`Server`, `IServer`) or
  non-blocking (`NioServer`): property prefix, port and secure, the life cycle (`startAndWait`,
  `getStartupError`, `getLocalPort`, `stop(timeout, interrupt)`, `join`) and access control
  (`authenticate`, `checkLogin`, `getVerifiedPrincipal`, `isAuthorized`, `get/setAccessControl`).
  `IServer` extends it and `NioServer` implements it, so code can take either server as an
  `IBaseServer`. `AUTHENTICATION_PROVIDER_PROPERTY` is declared there (still reachable as
  `IServer.` and `NioServer.AUTHENTICATION_PROVIDER_PROPERTY`), and `checkLogin`,
  `getVerifiedPrincipal` and `isAuthorized` are its defaults, no longer copied in `NioServer`
  and `Server`.

### Changed (needs a configuration change)

- `ServerMain.configure`: **the command line wins over the settings file** (it was the other way round). A
  setting the JVM already has (`java -Dname=value ...`) also wins over the file; the command line wins over both.

### Removed (needs a code change)

- The misspelled names deprecated in 1.0.0: `IPrincipal.getPermisssions` (implement `getPermissions`),
  `ICommandResponse.readResonse` (implement `readResponse`), `ICommandClient` and `IRequestContext`
  `get/setSeperator` (implement `get/setSeparator`), `DefaultRequestContext.get/setDefaultSeperator`,
  `IServer.AUTHENTICATOION_PROVIDER_PROPERTY`, `IGenericResponseCode.REPLY_300_GENERIC_TEMPOARY_OK` and
  `REPLY_400_GENERIC_TEMPOARY_ERROR`, `Server.DEFAULT_MAX_IDEL_CONNECTION` and `get/setServerGreating`, and the
  class `CertificateValidotorDialog` (use `CertificateValidatorDialog`).
- `Server.getSSLContext(sslOrTls, instanceName, keyStoreType, passPhrase, keyFileName)`: set the key store on the
  server (`setKeyStoreFileName`, `setKeyStorePassword` ...) and call `getSSLContext()`.

### Changed (needs a configuration change)

- Properties are read with `propertyName(name)` (`<prefix>.authenticationProvider`, `<prefix>.userFile`,
  `<prefix>.virtualThreads` ...): the name alone (`-DauthenticationProvider=...`) no longer applies to every
  server, since parley-core's `getProperty` now looks up exactly the name it is given.
- **Property names** (Parley 2.0.0; the old names are no longer read): `AuthenticationProvider` is
  `authenticationProvider`, `FrameTimeout` `frameTimeout`, `VirtualThreads` `virtualThreads`, and parley-core's
  server settings are lowerCamel too (`port`, `maxConnections`, `keyStoreName` ...).
  `FileBasedAcl.maxConcurrentHashes` and `FileBasedAcl.hashWaitMs` are `parley.net.acl.maxConcurrentHashes`
  and `parley.net.acl.hashWaitMs`.
- **Access control lists use the server's property prefix**, not its name: `IServer.getPropertyPrefix()` is
  new, and `FileBasedAcl`, `PropertyAuthenticator` and `NioServer` read `<prefix>.userFile`, `<prefix>.user0` ...
  `new Server(port, name)` and `new NioServer(port, name)` make the name the property prefix, so a server
  made that way reads `name.port`, `name.userFile` ... as its access control list did before.

## parley-net 1.1.0 (unreleased)

### Added

- **SCRAM from the access control list.** `IAccessControlList.supportsScram(hash)` and
  `getScramCredentials(user, hash)` (defaults: no, null), so a server can offer SCRAM-SHA-1 and
  SCRAM-SHA-256 with its own users. `ServerSaslAuthenticator` serves them when the list does;
  after a SCRAM success, `verified(user)` gives the principal. `IServer.getVerifiedPrincipal(user)`
  (and `NioServer.getVerifiedPrincipal`) is the principal of a user a SASL mechanism proved.
  `ScramCredentials.format()` / `parse(text)` keep credentials as text,
  `ScramMechanism.newCredentials(password)` makes them with a new salt, `ScramMechanism.hashOf(name)`.
- A tests jar (`parley-net-<version>-tests.jar`) with `ServerTestSupport`, for the protocols' tests:
  `writeKeystore(file)` writes the test keystore (`KEYSTORE_PASSWORD`) for a server's KeyStoreName.
- **An access control list that can't answer** (its database is down) isn't a wrong password:
  `AccessControlUnavailableException`, `IAccessControlList.findPrincipal(user)` (the default calls
  `getPrincipal`, so it never throws) and `IServer.checkLogin(user, credentials)` (and `NioServer.checkLogin`)
  say "try again later" apart from "failed". `authenticate` still returns null for both, and logs the outage.
  `getScramCredentials`, `getVerifiedPrincipal` and `ServerSaslAuthenticator.verified` throw it;
  `ServerSaslAuthenticator.isUnavailable()` tells why a SASL login failed.
- `FileBasedAcl` keeps SCRAM credentials after a hashed password
  (`{PBKDF2}...;{SCRAM-SHA-256}...;{SCRAM-SHA-1}...`, made by `FileBasedAcl --scram` or
  `hashPasswordWithScram`) and makes them for plain text passwords; it offers SCRAM only when every
  user in the file can use it. Servers whose users all have plain text passwords now offer SCRAM.
- `StoreLocks`: this JVM's lock domains for file servers (FTP, SFTP), one per served root, nested roots sharing
  one, with file lock names from the domain's root and `isLockFile` to keep clients out of the lock directory.
  `NamedLock.closeFromAnyThread()` is public, for work that ends on another thread.
- **Locks for servers** (`us.bringardner.parley.net.lock`): locks on names (a mailbox, a maildrop, a queue entry)
  that reach this JVM's threads and the other servers using the same stores. Now depends on parley-files 1.1.0.
  - `Locks.open(LockOptions.sharing(Sharing.OFF | HOST | CLUSTER))`, one per JVM; `locks.domain(name, root)` for
    each store; then `lock(name, mode, timeout)`, `tryLock(name, mode)`, `request(name)...acquire()` for every
    option, and `Locks.lockAll(names, mode, timeout)` across domains in one order.
  - Threads wait first come, first served, up to a timeout (`LockTimeoutException`); readers that come while a
    writer waits queue behind it. Reentrant by default, like `synchronized`; a request or the options can ask
    for locks that aren't. A shared holding can't be upgraded to exclusive.
  - Kept between servers by a provider: `region` (the store's own locks; liberal) or `lease` (lease
    directories; conservative; readers on several servers share a name), chosen from the store's capabilities
    with `auto`, or named in the options or `parley.net.lock.provider`; others through the
    `us.bringardner.parley.net.lock.spi` interfaces. An unsafe choice is refused unless allowed, and a server that
    would keep a store's locks differently from the others is refused.
  - A coordination store keeps every domain's locks in one place (`LockOptions.withCoordinationStore`).
  - `LockDomain.claimStore(serverId)`: a server's claim on its store, alone (OFF: a second server is refused)
    or shared (HOST, CLUSTER: refuses one that wants it alone). Servers in one JVM claim once.
  - `AtomicWrite.replace(file, lock, writer)`: a shared file replaced through a uniquely named temporary file,
    renamed into place (atomically where the store can) only while the lock is still held.

## parley-net 1.0.0 (2026-10-16)

BjlNetFramework is now **parley-net**, part of the Parley library family. It continues from
BjlNetFramework 1.0.1 (see [BjlNetFramework history](#bjlnetframework-history)); the changes since
then are below, with the renames first.

### Changed (needs a code change)

- Maven coordinates: `us.bringardner:bjl_net_framework` is now `us.bringardner.parley:parley-net`.
- Packages: `us.bringardner.net.framework` (and `.client`, `.server`, `.nio`) is now
  `us.bringardner.parley.net`.
- Module name (`Automatic-Module-Name`): `us.bringardner.parley.net` (none was set before).
- Property names that start with a class name change with the package, for example
  `us.bringardner.net.framework.server.Server.<name>` is now `us.bringardner.parley.net.server.Server.<name>`.
- Dependencies: `bjl_core` and `bjl_io` are now `parley-core` and `parley-io`.
- **Sessions run on virtual threads by default on Java 24 and later.** The `VirtualThreads`
  default is now AUTO (it was OFF): virtual threads where blocking I/O no longer pins a carrier
  thread (JEP 491), platform threads on Java 11-23, so nothing changes there. A server that must
  keep a platform thread per session on Java 24+ calls `setVirtualThreads(OFF)` or sets the
  `VirtualThreads` property to `OFF`.

### Changed (may need a code change)

- `Server.getSSLContext(name)` accepts only TLS or SSL mechanism names (`TLS`, `SSL`, `TLS-C`,
  `TLS-P`, `TLSv1.3` ...); anything else throws `IOException`. The name no longer selects a TLS
  version: use the socket's enabled protocols (for example `SecureBaseObject.PROPERTY_FORCE_TLS_VERSION`).
- `doAdmin()` (the idle connection check) runs on the server's scheduler thread instead of between
  accepts. A subclass that overrides it now runs on that thread.
- Under a burst of logins, a password check can fail after waiting `hashWaitMs` for its turn (the
  client can retry), instead of every login slowing every session.
- `Connection`'s TLS upgrade and `Client.setTrustAllCertificates(true)` use `bjl_core`'s `TlsSockets`
  and `TrustAllCertificates`. Behaviour is unchanged.

### Fixed

- `Server` ignored `BindAddress` / `setBindAddr`: it always listened on every interface, so a server
  meant for this machine only (an admin port, say) could be reached from the network. `NioServer`
  already used it.

- **STARTTLS / AUTH TLS used a new TLS context for every upgrade (BJL-38).** `getSSLContext(name)`
  switched the server's protocol to the name the client sent, built a context and switched back:
  the server's main context was thrown away each time, no session could be resumed (so FTP data
  connections couldn't resume the control session), and another thread could get the wrong context
  during the switch. Every upgrade now uses the server's one context.
- **Without an access control provider, every command took the server lock** to look the provider
  property up again and logged "No access control defined" (BJL-42). It is now looked up and logged once.
- **TLS sessions ended with a `user_canceled` alert** before `close_notify` (Java's close of a TLS 1.3
  socket), which GnuTLS clients such as FileZilla and lftp report as a fatal error (BJL-2). Only
  `close_notify` is sent now.
- The connection's write lock is a lock, not `synchronized`, so a virtual thread flushing to a slow
  client doesn't hold on to its carrier thread on Java 21-23 (BJL-55).

### Added

- `client.UpstreamHealth`: what a client knows about one upstream server: smoothed response time
  and the timeout it suggests, failures in a row, an exponential hold-off with probing while every
  server is held off, and `order`/`soonest` to choose among several. From parley-dns (`ServerA`).
- `NioServer.setServerChannel(channel)`: serve a channel the caller has already bound (to know the
  port before the server starts, or an inherited channel) instead of opening one at start.

- `AbstractCommandProcessor.replyLineTooLong(max)`: a request line over the connection's limit is
  now answered (default `500 Line too long (max N bytes)`; a protocol overrides it for its own
  reply) before the session ends. It used to end without a reply.

- **Limits per client** (from parley-core): `MaxConnectionsPerClient` caps the connections one client
  address may have, so a single host can't take every place under `MaxConnections` /
  `setMaxClients`, and `AllowedClients` lists the addresses allowed to connect; others are closed as
  soon as they are accepted. `Server` and `NioServer` both apply them. Both default to no limit.
- **NIO deadlines**: `INioConnection.setDeadline(ms)` / `clearDeadline()` and
  `INioHandler.onDeadline` (default: close), for things that must happen in time however much
  traffic there is, such as logging in. Checked with the idle checks (about once a second).
- **NIO frame time limit**: `NioServer.setFrameTimeout(ms)` (property `FrameTimeout`, default 0 =
  none) closes a connection whose frame doesn't arrive in time once it has started (with TLS, also a
  record or the handshake). A client sending one byte at a time is never idle, so the idle time alone
  let it hold a connection for ever. Time spent waiting on the handler (reading paused, input
  buffer full) doesn't count.
- `LengthFieldFrameDecoder.frame(payload, lengthFieldSize)`, for 1 and 2 byte lengths (DNS over TCP
  uses 2).
- `FatalErrorHandler` (from parley-dns): logs every thread that dies from an uncaught error and, when
  installed with halting on, stops the process on a `VirtualMachineError` (OutOfMemoryError...) so a
  supervisor can start a clean one.

- **Session states**: `StateMachine` (a session's state as an enum, optionally with the legal
  moves) and `IStatefulCommand` (the states a command is valid in). `AbstractCommandProcessor`
  checks them before running a command when the processor returns a machine from
  `getStateMachine()`; `replyInvalidState` sets the reply. Nothing changes for a processor that
  doesn't override `getStateMachine()`.
- **Capabilities** (`us.bringardner.parley.net.capability`): `Capability` and `CapabilitySet`
  render and parse what EHLO, CAPA, FEAT and CAPABILITY list (one per line, or IMAP's inline
  `AUTH=PLAIN`), and `CapabilityRegistry` decides per session what to offer (STLS only before
  TLS, AUTH mechanisms only after it, ...).
- **SASL** (`us.bringardner.parley.net.sasl`): a protocol independent server and client SPI
  (`ISaslMechanism`, `ISaslServer`, `ISaslClient`, `ISaslAuthenticator`) with PLAIN, LOGIN,
  CRAM-MD5, SCRAM-SHA-1, SCRAM-SHA-256 and XOAUTH2. `SaslServerDriver` runs an exchange given
  only how the protocol sends a challenge and reads a response (`ISaslChannel`), and
  `SaslMechanisms` lists what to advertise. `ServerSaslAuthenticator` checks PLAIN and LOGIN
  against the server's access control list. SASLprep is not applied and channel binding
  (`-PLUS`) is not offered.
  `SaslClients` creates the client side of the password mechanisms by name and picks one from
  what a server offers, in the caller's order of preference.
- **A non-blocking (NIO) framework, package `nio`.** For
  protocols where both ends send at any time or many channels share one connection (SSH, WebSocket,
  MQTT...), and for many connections on Java 11-20 without a thread each. `NioServer` (an
  `AbstractCoreServer`, configured by the same properties) accepts on a non-blocking channel and
  serves its connections from a few `NioReactor` selector threads; `NioClient` connects the same way.
  Input is split into frames by an `IFrameDecoder` (`LineFrameDecoder`, `LengthFieldFrameDecoder`,
  `RawFrameDecoder`), which a handler can change between frames, and passed to an `INioHandler`
  (`onConnect`, `onMessage`, `onIdle`, `onError`, `onClose`): one call at a time per connection, on
  the reactor thread or a handler executor. Writes are queued, with `getPendingWriteBytes()` and
  `pauseReading()` / `resumeReading()` for flow control. TLS uses `SSLEngine` with the server's or
  client's `SecureBaseObject` settings: from the first byte (`setSecure(true)`) or `startTls()` for
  STARTTLS. Logins use the same `IAccessControlList` as `Server`. The blocking `Server` remains the
  simpler choice for request / response protocols, with virtual threads on Java 21+.
- **Access control without an `IServer`.** `IAccessControlList.initialize(String serverName)` sets up
  an access control list for a server known only by name (for example the non-blocking
  `nio.NioServer`). `FileBasedAcl` and `PropertyAuthenticator` implement it and their
  `initialize(IServer)` calls it; the interface's default throws `UnsupportedOperationException`, so
  existing implementations still compile. The read only principal `Server.authenticate()` returns is
  now the public class `ImmutablePrincipal`, so other servers can hand out the same kind.
- **Session tasks and a scheduler (BJL-59).** `Server.startTask(session, thread)` starts a thread that
  belongs to a session: it runs on the same kind of thread as sessions, gets a name, keeps the idle
  check from closing its session, and is stopped when the session ends or the server stops
  (`setTaskStopWait()`, default 5 seconds). `schedule()` and `scheduleAtFixedRate()` run work on the
  server's own scheduler thread. `IServer` has default versions for servers that don't manage tasks.
- **Virtual threads for sessions (BJL-51).** `Server.setVirtualThreads(OFF | ON | AUTO)` or the
  `VirtualThreads` property. OFF (the default) is unchanged; ON uses virtual threads on Java 21+;
  AUTO only on Java 24+. Safe on Java 21-23 with `bjl_io` 1.0.1 or later (its line reader uses a lock).
- **Pipelining (BJL-43).** `CommandClient.executeCommands(list)` sends several commands at once (at
  most `MAX_PIPELINED`, 64, per batch) and reads the replies in order, one round trip per batch
  instead of per command (for example SMTP PIPELINING, RFC 2920). `ICommandClient` has a default
  that runs them one at a time.
- **Multi-line replies in one write (BJL-41).** `Connection.writeLines(list)` /
  `IConnection.writeLines` and `AbstractCommandProcessor.reply(list)` send several lines with one
  flush, so a `211-` ... `211 End` reply goes out as one TCP segment or TLS record, not one per line.
- **TLS session resumption for clients (BJL-39).** Clients share one TLS context per protocol and trust
  mode, so a client that reconnects to the same server resumes its session instead of a full
  handshake. `Client.setContext()` / `getContext()` give a group of clients their own context.
- **A limit on concurrent password hashing (BJL-40).** Each PBKDF2 check takes a few hundred
  milliseconds of CPU by design, so a burst of logins could use every core. `FileBasedAcl` runs at most
  `setMaxConcurrentHashes()` at once (default half the cores) and a login waits up to `setHashWaitMs()`
  (default 30 seconds) for its turn (properties `FileBasedAcl.maxConcurrentHashes` and
  `FileBasedAcl.hashWaitMs`).
- **Keep-alive.** Accepted sockets get SO_KEEPALIVE when `bjl_core`'s `KeepAlive` setting is on
  (`setKeepAlive(true)`, default off), so clients that vanish without closing are noticed.

### Deprecated

- `Server.getSSLContext(protocol, algorithm, keyStoreType, password, keyFile)`: set the key store on the
  server (`setKeyStoreFileName`, `setKeyStorePassword` ...) and use `getSSLContext()`, or configure a
  `bjl_core` `SecureBaseObject`. It now does the latter itself instead of loading the key store with its
  own code; the result is the same.

## BjlNetFramework history

Releases made before the library became parley-net, as `us.bringardner:bjl_net_framework` (BjlNetFramework).

## 1.0.1

### Fixed

- `Server.stop()` only set `stopping`, so a server waiting in `accept()` kept running until the accept
  timeout (5 seconds by default). It now closes the listening socket, so it stops at once.
- A stopped `Server` could not be started again: it kept the closed listening socket. A new one is
  created on the next start.

## 1.0.0

First stable release. It contains breaking changes from 0.1.x; see
[Upgrading from 0.1.x](#upgrading-from-01x) below.

Requires Java 11, `bjl_core` 1.0.0 and `bjl_io` 1.0.0 (both have their own breaking changes,
see their changelogs).

### Breaking changes

- **Client TLS certificates are validated.** `Client` used to accept any server certificate.
  It now trusts the JVM trust store plus certificates the user approved through
  `DynamicTrustManager`, and checks that the certificate matches the host name.
  `setTrustAllCertificates(true)` restores the old behavior; `setVerifyHostname(false)` turns
  off only the host name check.
- **Timeouts are on by default.** Server connections time out reads after 60 seconds
  (`Server.setConnectionTimeout`), clients after 5 minutes (`setTimeout`, or the `readTimeout`
  property). Clients also have a 30 second connect timeout. Use 0 for the old wait-forever behavior.
- **Lines are limited to 64 KiB.** A longer line ends the session with a `LineTooLongException`.
  Change it with `Connection.setDefaultMaxLineLength` or `setMaxLineLength`, 0 for no limit.
- **A failing command no longer ends the session.** A `RuntimeException` from a command is
  logged and the client gets a `500` reply; only I/O errors end the session. The exception text
  is no longer sent to the client.
- **`DefaultRequestContext`**: a one character separator is literal (`|` and `.` were regex
  operators), and `getRemainingTokens()` returns the rest of the line exactly as received.
- **`Server.getServerSocketFactory(boolean)` / `getSocketFactory(boolean)`** throw
  `IllegalStateException` with the cause instead of returning `null`.
- **`DynamicTrustManager`** extends `X509ExtendedTrustManager` (it no longer extends
  `BaseObject`) and approvals are tied to the host. Approvals saved by 0.1.x still apply to any host.
- **Permissions are stored by name** in `AbstractPrincipal`, so duplicates are ignored and
  `remove()` really revokes. The package-private `permissions` field is now a `Map`.
- **Server runtime values**: setting `null` removes the value, and `setRuntimeValues` copies
  the map it is given.
- **Removed** `Server.getBufferSize()`, `setBufferSize()` and `DEFAULT_BUFFER_SIZE` (never
  used) and the unused `ISession` interface.

### Deprecated

Misspelled names have correctly spelled replacements. The old names still work in 1.x and
will be removed in 2.0.

| Deprecated | Use |
|---|---|
| `IPrincipal.getPermisssions()` | `getPermissions()` |
| `ICommandResponse.readResonse()` | `readResponse()` |
| `ICommandClient` / `IRequestContext` `getSeperator()`, `setSeperator()` | `getSeparator()`, `setSeparator()` |
| `DefaultRequestContext.getDefaultSeperator()`, `setDefaultSeperator()` | `getDefaultSeparator()`, `setDefaultSeparator()` |
| `Server.getServerGreating()`, `setServerGreating()` | `getServerGreeting()`, `setServerGreeting()` |
| `IServer.AUTHENTICATOION_PROVIDER_PROPERTY` | `AUTHENTICATION_PROVIDER_PROPERTY` |
| `REPLY_300_GENERIC_TEMPOARY_OK`, `REPLY_400_GENERIC_TEMPOARY_ERROR` | `REPLY_300_GENERIC_TEMPORARY_OK`, `REPLY_400_GENERIC_TEMPORARY_ERROR` |
| `Server.DEFAULT_MAX_IDEL_CONNECTION` | `DEFAULT_MAX_IDLE_CONNECTION` |
| `CertificateValidotorDialog` | `CertificateValidatorDialog` |

In 1.x, classes that implement `IPrincipal` or `ICommandResponse` still implement the old
method (`getPermisssions`, `readResonse`); the new one is a default method that calls it.

### Added

- `Server.startAndWait(timeout)` and `getStartupError()`: a server that can't start (port in
  use, bad key store or password, missing factories) is reported instead of only logged.
- `Server.setMaxClients()` and `setServerBusyMessage()` to limit concurrent connections.
- `Server.setConnectionTimeout()`, `setMaxIdleConnection()`, `getLocalPort()` (useful with
  port 0), `setReuseAddress()`, `setBacklog()`, `setTcpNoDelay()`.
- `MultiLineCommandResponse` for FTP / SMTP style `250-` replies.
- `Client.getLastConnectError()`, `setConnectTimeout()`, `setTrustAllCertificates()`,
  `setVerifyHostname()`, `setTcpNoDelay()`, `Client.setDefaultReadTimeout()`, and the
  `readTimeout` / `connectTimeout` properties.
- Hashed passwords for `FileBasedAcl` / `PropertyAuthenticator`: `FileBasedAcl.hashPassword()`
  (or its `main()`) creates a salted PBKDF2 value to put in the password field.
- `IAccessControlList.authenticateUnknownUser()` so logins for unknown users take as long as
  real ones.
- `DynamicTrustManager.removeTrusted(host)` and `CertificateValidator.validate(cert, host)`;
  `CertificateValidatorDialog` shows the host.
- `Connection.setMaxLineLength()` / `setDefaultMaxLineLength()`.
- A javadoc jar is published with the sources jar.

### Fixed

- Thread safety: the server's client list and runtime values, lazily created access control,
  and `DynamicTrustManager`'s approvals are safe to use from many connections at once.
- Sessions that switched to TLS were never removed from the server's client list, and one bad
  entry stopped idle connections from being closed. Idle connections are now also closed when
  the server is quiet.
- The accept thread no longer writes the greeting or runs TLS handshakes, so one slow client
  can't stop new connections; a failed hand off closes the socket; an unexpected error no
  longer stops the server.
- A user who isn't logged in gets "not authorized" instead of a dropped connection.
- `negotiateSecureSocket()` works on the client side (it was hard coded to server mode), checks
  "already secure" before touching the live TLS socket, and only switches the socket factory
  after a successful handshake. A client that reconnects after STARTTLS starts in plain text.
- Connections accepted by a TLS server socket report `isSecure()`, so STARTTLS on them is refused.
- `Server.getSSLContext(String)` ignored the requested protocol.
- `AbstractPrincipal.setParameters()` cleared the caller's map and left the principal unchanged.
- Plain text passwords are compared in constant time, and the user file is read as UTF-8.
- A malformed reply code gives a `500` response instead of `NumberFormatException`.
- The key store file is closed after loading; `DynamicTrustManager` saves its file atomically.

### Upgrading from 0.1.x

1. Change the dependency to `bjl_net_framework` 1.0.0 (it brings `bjl_core` and `bjl_io` 1.0.0).
2. Clients connecting to servers with self-signed certificates: add the certificate to the JVM
   trust store, set a `CertificateValidator` (for example `VisualCertificateValidator`) with
   `DynamicTrustManager.setDefaultValidator()`, or call `setTrustAllCertificates(true)`.
3. If commands legitimately wait longer than the new timeouts, or read lines longer than
   64 KiB, raise the limits (see Breaking changes).
4. Replace deprecated names; your IDE lists them as warnings.
5. Remove calls to `Server.getBufferSize()` / `setBufferSize()` and uses of `ISession`.
