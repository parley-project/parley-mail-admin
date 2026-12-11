# parley-mail-admin

A web application that manages the **Parley** mail suite from a browser: `parley-smtp`,
`parley-imap` and `parley-pop3`, all serving one mail store with one users file, with FTP for the mail
users and DNS. It is the mail suite's application, in two parts built from this project:

- **the server side** (`us.bringardner.parley.mail.admin.server`, published as
  `parley-mail-admin-VERSION-server.jar`): the launcher that runs the suite's servers together, every
  server's provider (`smtp`, `submission`, `submissions`, `imap`, `imaps`, `pop3`, `pop3s`, `ftp`,
  `ftps`, `dns`), what the servers share (`ServerContext`, one parley-iam user registry per users file
  with `SharedUsers`, and their JMX beans, the stores' and the SMTP queues' among them), the suite's FTP
  user registry (`FtpUserRegistry`, see [FTP logins](#ftp-logins)), and `StoreSetup` (a store's and its queue's settings made in a store that
  isn't on the local disk, for the packaging's `parley-servers-setup`). It uses no web classes
  (`ServerPackageTest`), so the servers run without the web application;
- **the web application** (`parley-mail-admin-VERSION.war`): the pages, managing the servers with JMX.
  The DNS page writes the shared zone's file and a new domain's zone file itself (the DNS server only
  reads zone files) and tells the DNS server to read them again, so the admin runs where the DNS
  server's files are.

The servers can run either

1. in this application's process (the servlet container's): the default; or
2. as services of their own (`LauncherMain`, run by systemd, launchd or a Windows service, with the
   server jar and the protocol modules on the class path), alone or several per process, with this
   application managing them over their JMX addresses. The servers don't need it: it's a convenience.

Each server stands alone in the launcher: one that can't start, or stops by itself, is FAILED with
its error (the Dashboard shows it) and the others keep running; a process exits only when no server
in it is running.

Either way they read the same settings files, in the settings folder (below), which the pages edit.
It gives you pages to:

| Page | What it does |
|---|---|
| Dashboard | Where the servers run. Each service (SMTP, Submission, Submission over TLS, IMAP, IMAP over TLS, POP3, POP3 over TLS): state, port, TLS, uptime, open connections (with who is logged in); start, stop, restart; turn it on or off (it is added to or taken out of `parley.servers`, the list of services that run, and started or stopped); start or stop all. A new system runs no service (`parley.servers` is empty): none can work before the first administrator is made, whose domain becomes the primary domain, and the administrator turns each service on. The `parley-mail` launcher waits while the list is empty, so a service manager doesn't restart it in a loop. Existing settings files are never replaced, so an upgrade keeps what is turned on. Recent warnings and errors. |
| Domains | The local domains (the suite serves several): add and remove them, see each one's users and aliases, make its DKIM key, and get the DNS records to publish (MX, SPF, DKIM, DMARC). |
| Users | Add, edit and delete users, per domain or for every domain: password, permissions (READ, WRITE, ADMIN), maildrop, groups, and how much mail they keep. The servers read the users file again themselves: those in this application at once, services within `parley.net.acl.reloadInterval` (15s). A user's **Mailboxes** button shows who may use each of the user's mailboxes over IMAP and changes it (see [Mailbox ACLs](#mailbox-acls)). |
| Aliases | Aliases per domain or for every domain; kept as attributes of the users and groups in the user registry. |
| Queue | The messages waiting in the SMTP queue, each recipient's status and last result; read a message, retry it now, delete it, or retry them all. |
| History | Every message the SMTP queue took and every delivery attempt, by date, address, id or result, and the whole story of one message (the history files the SMTP servers write). |
| Logs | This application's log as it's written (with the servers' entries when they run in it), filtered by level, source (SMTP, IMAP, POP3, store, network, admin) and text; set each source's log level; and the log files: this application's, the servers' (`parley.log.file` in a settings file) and any others named in the settings, read from their end or downloaded. |
| Settings | Every setting, in the files the servers read: the ones every server shares (mail root, TLS key store, the users file) and each protocol's and each listener's own, with what they do and their defaults. Saving says which services need a restart and offers to do it. |

The pages look like parley-files-viewer: swing-widgets' gradient look, with the same eight themes
(Gold, the default, Dark, Light, Copper, Sage, Ocean, Slate and Plum), picked at the right of the
top bar (with who is logged in and Log out) and remembered by the browser. Their colors are the `.theme` files' values, at the top of
`src/main/webapp/css/app.css`.

It's a Maven war project (`packaging war`, Jakarta Servlet 6.0), so it imports into Eclipse as a
Dynamic Web Project and runs on Tomcat 10.1 or later.

## Build

Needs Java 11 or later at run time; the Parley modules it uses (`parley-smtp`, `parley-imap`,
`parley-pop3`, `parley-brand` and what they bring in) must be in the local Maven repository, as for
the other Parley projects (parley-build builds them).

```
mvn verify
```

makes `target/parley-mail-admin.war` and runs the tests: `StoresTest` (the settings, users and
aliases files, the history and log files, permissions kept on rewrite), `WebAppTest`, which runs
the whole application in an embedded Tomcat with the mail servers on free ports and uses it as the
pages do: it creates the first administrator, adds a domain, a DKIM key, a user and an alias, sends
mail through SMTP, finds it in the history and in POP3, works the queue, the logs and the settings;
and `RemoteModeTest`, which runs SMTP and POP3 in a launcher behind a JMX RMI connector and manages
them over its JMX address.

## Eclipse

1. **Import:** File > Import > Maven > Existing Maven Projects, and pick this folder. m2e (with its
   WTP support, part of "Eclipse IDE for Enterprise Java and Web Developers") makes it a Dynamic Web
   Project with the Dynamic Web Module 6.0 facet. If the Parley projects it uses are open in the
   workspace, it uses them directly, so changes and breakpoints in them work too.
2. **A server:** Window > Preferences > Server > Runtime Environments > Add > Apache Tomcat v10.1 (or
   v11.0), and point it at a Tomcat installation.
3. **Run or debug on Tomcat:** right-click the project > Run As (or Debug As) > Run on Server. The
   pages are at http://localhost:8080/parley-mail-admin/.
4. **Or without a server:** open `src/test/java/.../DevServer.java` and Run As (or Debug As) > Java
   Application. It starts an embedded Tomcat on port 8080 serving the project's pages directly
   (a change to a page shows on the next reload). `-Dport=`, `-DcontextPath=`,
   `-Dparley.mail.admin.home=` and `-Dparley.mail.admin.settingsDirectory=` change the defaults.
5. **Tests:** right-click `src/test/java` > Run As > JUnit Test.

The first start makes the admin home (below), and `parley-mail.properties` in the settings folder
unless it's there, with settings for trying the suite out: the services on high ports (SMTP 2525,
Submission 2587, IMAP 2143, POP3 2110, and their implicit TLS twins on 2465, 2993, 2995, skipped
until there's a key store), the
domain `localhost`, and the mail in `<home>/mail`. The first page then asks you to create the first
administrator.

## Deploying

Copy `parley-mail-admin.war` into Tomcat's `webapps` (10.1 or later). Nothing here assumes which
user or group Tomcat (or a server run as a service) runs as: files the pages rewrite keep their
permissions and group, and new ones (DKIM keys too) get the process's usual permissions, so give
the folders the group and permissions you want the servers to share.

### A mail store in a database

The war has no JDBC file source or driver by default. To run it on a store the servers keep in MySQL
(`parley.mail.dataStore=filesource:/?sourcetype=jdbc&...`, with the connection in the URL), build it with the `mysql-store` profile, which adds `parley-files-jdbc` and
the MySQL driver to `WEB-INF/lib`:

```
mvn -Pmysql-store package
```

Tomcat's own settings are not in the war: the web application reads the database password from a file of
its own, owned by the user Tomcat runs as with mode 600 (a secret file named by `@file:` must be readable by
that user alone), named in `JAVA_OPTS` (for example in `/etc/default/tomcat10`):

```
-Dparley.mail.dataStore='filesource:/?sourcetype=jdbc&url=...&user=...&password=@file:/etc/parley/mail-db-admin.password'
```

The URL carries the connection (there are no `.url`, `.user` and `.password` settings of their own any more), and the password in it is a
reference, never the password. `parley.mail.root` (for example `/mailstore`) is a path inside that data store.

Name the settings' paths without a `filesource:` URL (for example `/mailstore/.smtp-queue/aliases.txt`):
`filesource:` URLs are not available inside the web application.

### The servers in this application (the default)

With `parley.mail.admin.jmxUrl` empty, a `ServerLauncher` (the server side's) in the web application runs
every service (ids `smtp`, `submission`, `submissions`, `imap`, `imaps`, `pop3`, `pop3s`) from the
settings folder's files; stopping or undeploying the web application stops them. Their JMX beans
(`us.bringardner.parley:type=Server,name=<id>`, `type=Launcher,name=ParleyMailAdmin`, and each
running SMTP server's queue, `type=MailQueue,name=<id>`) are on the JVM's platform MBean server, so jconsole sees them too.
`parley.mail.admin.autoStart` (true) starts the services `parley.servers` lists (Turn on on the Dashboard) when it starts.

- **The store's sharing:** the servers of this application are several servers on one store, so
  the store's `sharing` (Settings > Store) must be `host` (or `cluster`); another Parley mail server
  on the same mail root needs the same.
- **Low ports:** on a real server set the ports to 25, 587, 465, 143, 993, 110 and 995 (Settings >
  Listeners). The JVM must be allowed to bind them (on Linux, for example, `setcap
  cap_net_bind_service=+ep` on the java binary, or systemd's `AmbientCapabilities`).
- **HTTPS for the pages:** passwords and the session cookie go to the pages, so serve them over
  HTTPS (a Tomcat HTTPS connector, or a reverse proxy) and set `<secure>true</secure>` in the
  session cookie configuration of `web.xml`. Better still, don't expose them to the internet.
- **The admin home** is the `parley.mail.admin.home` system property (in `CATALINA_OPTS`), the
  context parameter of the same name in `web.xml`, the `PARLEY_MAIL_ADMIN_HOME` environment
  variable, or `~/.parley/mail-admin`.
- **The settings folder** is the `parley.mail.admin.settingsDirectory` system property or context
  parameter, else parley-net's `ServerMain.confDir()` (`/etc/parley`, Windows `%ProgramData%\Parley`,
  or the folder of the file `PARLEY_CONF` names) when it exists, else the admin home.

### The servers as services

Run the servers with the suite's launcher (`LauncherMain`, in the server jar; see parley-mail's
"Running the mail suite"), with remote JMX turned on, e.g.

```
java -Dcom.sun.management.jmxremote.port=9010 -Dcom.sun.management.jmxremote.host=localhost \
     -Dcom.sun.management.jmxremote.authenticate=false -Dcom.sun.management.jmxremote.ssl=false \
     -cp ... us.bringardner.parley.mail.admin.server.LauncherMain parley.servers smtp,submission,imap,pop3
```

and set `parley.mail.admin.jmxUrl` (Settings > Admin) to its JMX service URL,
`service:jmx:rmi:///jndi/rmi://localhost:9010/jmxrmi`; several launcher processes (SMTP in one, IMAP
and POP3 in another, say) are several URLs, comma separated. `parley.mail.admin.jmxUser` and
`parley.mail.admin.jmxPassword` are the credentials when JMX asks for them; without a password,
`parley.mail.admin.jmxPasswordFile` names a file whose first line is it (the parley-servers package
makes `/etc/parley/jmx/admin.password` and names it). A server no launcher
runs shows as unavailable. The application then starts nothing itself, and stopping it leaves the
services running.

- The launchers must read the settings folder this application edits (the same machine, the same
  `/etc/parley` or `PARLEY_CONF`); the Dashboard warns when a launcher reads files elsewhere.
- A start or restart from the pages makes the launcher read the settings files again first.
- Servers in separate processes on one mail store need the store's `sharing=host` (Settings > Store).
- Starting or restarting servers over a JMX connection that asks for a password needs parley-net's
  launcher to run its bean operations on its own thread (parley-net branch `service-main4`): on JDK 21
  a server started in the authenticated caller's security context fails as it makes its threads.
- Protect JMX as you would the servers' settings: anyone who reaches it can stop them.

## The settings folder

| File | What |
|---|---|
| `parley-mail.properties` | What every mail server shares (mail root, users, TLS key store, ports ...), and this application's own `parley.mail.admin.*` settings, which the servers ignore. |
| `parley-smtp.properties`, `parley-imap.properties`, `parley-pop3.properties` | Each protocol's own, read after the shared file (they win for their servers). |

The Settings page changes a setting in the file that has it, and puts a new one in its protocol's
file (`parley.mail.smtp.*`, `parley.mail.submission.*` and `parley.mail.submissions.*` in
parley-smtp.properties, and so on), anything else in the shared file; comments and order are kept.
The files are read again when they change outside the pages. A setting the JVM was given with `-D`
wins over the files, and the page says so.

Each server reads only its own settings, under its prefix, so the SMTP, Authentication, IMAP and
POP3 tabs have a server picker: the submission server's `parley.mail.submission.requireTls` is
not the relay's `parley.mail.smtp.requireTls`. A change marks only the servers that read it as
needing a restart.

A change on the Domains and Aliases pages (a domain added or removed, a DKIM key made, an alias
saved or deleted) is used at once, with no restart: the admin has every running SMTP server that
uses the relay's queue read its domains, aliases file and DKIM keys again (parley-smtp's
`MailQueueMXBean.reload`), and, for a domain or a DKIM key, the Parley DNS server read its zones
again, so the domain and its DKIM record are served now. If a server can't, the change is still
saved, the page says why, and a restart uses it.

DKIM: the primary domain's key is the shared one. The admin keeps the queue's `dkim.shared` set to
the primary domain while it has a key, and every domain without a key of its own signs with it, as
itself (parley-smtp); with Parley DNS each such domain gets the key's record from the shared zone,
so it needs no zone file. "Make DKIM key" on another domain gives it a key of its
own, whose record the admin puts in that domain's zone (which then has a file). The DNS records
list shows the record a domain needs either way, for a DNS provider elsewhere.

The mail store and the SMTP queue carry their own settings, in their own files, which every server
using them reads (parley-mail's and parley-smtp's READMEs); the Store and Queue tabs edit them where
the servers read them, on the mail root's file system:

| File | What |
|---|---|
| `<mail root>/.parley-store.properties` | The store's (Store tab): `sharing`, `lockDomain`, `lockProvider`, `allowUnsafe`. The servers don't read `sharing`: the application reads it and tells each server it starts (a server not told assumes `host`), so every server that uses the store gets the same. |
| `<mail root>/<queue>/queue.properties` | The queue's (Queue tab), in the relay's queue folder (`parley.mail.smtp.queue`, default `.smtp-queue`): `hostname` and `domains` (required), `aliases`, `postmaster`, delivery, smart host, history, DKIM signing, ARC sealing and DMARC reports. |

A store or queue without its file isn't used, and the servers refuse to start; the Dashboard says
so, and setting one of its settings makes the file. A queue file made here names the aliases file
the Aliases page edits. The host name (Settings > SMTP) is one value: the queue's `hostname` and each
SMTP server's (`parley.mail.smtp.hostname`, `parley.mail.submission.hostname`,
`parley.mail.submissions.hostname`). Nothing is taken from another setting or the machine's name.

## The admin home

| File | What |
|---|---|
| `users.txt` | The users (`parley.iam.registry.file`), in parley-net's FileUserRegistry format; the servers read it again when it changes. |
| `aliases.txt` | The aliases, when the queue names no other file (its `aliases`). |
| `logs/parley-mail.log` | This application's log (rotated at `parley.mail.admin.logFileSize`, 5 old files kept). |
| `dkim/` | DKIM keys made on the Domains page, each with its DNS record. |
| `mail/` | The mail store (`parley.mail.root`) of a new home. |

The SMTP history is the queue's own: `smtp-YYYY-MM-DD.jsonl` files in `<mail root>/.smtp-history`
(the queue's `historyDirectory`), kept its `historyDays` (30) days.

## Several domains

All local domains are in the queue's `domains` (the Domains page). Users and aliases can belong
to one domain or to all of them:

- `tony@example.com` gets mail for tony@example.com only; its maildrop is `example.com/tony` unless
  you give another. It logs in to IMAP and POP3 as `tony@example.com`.
- `tony` (no domain) gets mail for tony@ every local domain, as with one domain.
- An alias `sales@example.com: tony, jose@example.org` is for example.com only; a member without @
  takes the alias's domain (here tony@example.com, then tony).

This uses parley-smtp's virtual domains (`LocalDelivery.find(MailAddress)`): aliases are looked up
before users, and the full address before the local part.

## Mailbox ACLs

IMAP's access control lists (RFC 4314) say who may use each mailbox: its owner and the users, groups or
`anyone` the owner (or someone with the `a` right) has shared it with. An IMAP client changes them with
SETACL and DELETEACL; here, the Users page's **Mailboxes** button lists a user's mailboxes with their
entries, and sets or removes an entry for a user, a group or anyone, positive or negative.

1. Rights are RFC 4314's `l r s w i p k x t e a` (hover over one to see what it allows). A user's rights are
   those of the entries that name the user, one of the user's groups or `anyone`, less those of the negative
   entries; the permissions still limit them (without WRITE a user can only read).
2. A mailbox with no entry for its owner gives the owner every right. The owner's own rights can be narrowed,
   but the owner always keeps `l` and `a` (so can't be locked out); Reset gives every right back.
3. A group is written `$name@domain` in an ACL. A user's groups are set in the Add and Edit user dialogs, each
   with its domain (`sales@example.com`), and kept in the users file as FileUserRegistry's `groups=a;b`.
4. A user is named as the users file names it; one the file doesn't have is refused, as IMAP's SETACL refuses it.
5. Deleting a user takes the user out of every other user's ACLs and out of the share index
   (`.imap-shares`), so LIST no longer offers anything to the user's name. The user's own mail is kept.

The ACL files belong to the mail store, so the changes go through a running mail server (IMAP, POP3 or
SMTP): each registers parley-mail's `MailStoreAdminMXBean` (`us.bringardner.parley:type=MailStore`) and
changes the files under its own locks on the store, as SETACL does, whether it runs in this application or
as a service. With no mail server running the dialog says so and nothing can be changed; a user deleted then
stays named in the ACLs (the page says so: delete the entries later, or delete the user again after
re-adding it).

## How it fits together

- `AdminApp` makes everything and is usable without a servlet container; `web.AdminContextListener`
  makes it when the web application starts and closes it when it stops.
- `suite.MailSuite` manages the servers through JMX: parley-net's `ParleyServerMBean` (state,
  start, stop, restart, connections and who they are) and `ParleyLauncherMBean` (read the settings again), and
  parley-smtp's `MailQueueMXBean` for the Queue page; in this application's own launcher or over
  `parley.mail.admin.jmxUrl`. A running service whose settings (or, for SMTP, aliases file) changed
  since it started says "restart", except the queue's domains, aliases and DKIM keys once
  `reloadQueue` had the SMTP servers read them again. The SMTP services of a process share one queue (made when the
  first one starts), so a change to an SMTP setting restarts that process's running SMTP services
  together.
- `users.MailboxAcls` shows and changes the users' mailbox ACLs through the store bean a running mail
  server registers (parley-mail's `MailStoreAdminMXBean`; `MailSuite.storeAdmin()` finds it).
- `settings.SettingsService` edits the settings files; `settings.SettingsCatalog` describes the
  settings the Settings page offers (any other `parley.*` setting can go on its Other tab).
- `users.UserService` is a thin layer over the application's parley-iam `UserRegistry`, the class the setting
  `parley.iam.registry` names (default parley-net's `FileUserRegistry`, reading `parley.iam.registry.file`), made
  from the settings like the servers' registry. The registry decides who may change what and keeps the last
  administrator; the service adds this application's rules (password length, local domains, maildrops, group
  names). A change is one parley-iam change set made as the signed-in administrator, so the file is written once.
  The first administrator (made by the `setup` endpoint while there is none) is the registry's own bootstrap rule.
  `users.AliasStore` edits the aliases file.
  Passwords are stored as PBKDF2 hashes with SCRAM-SHA-256 and SCRAM-SHA-1 credentials, so every
  login mechanism works.
- `FileRewrite` writes a file through a temporary file and a rename, keeping the original's
  permissions and group.
- `log.LogPageHandler`, a java.util.logging handler on the `us.bringardner` loggers, gives every entry
  to `log.LogBuffer` for the Logs page and the log file: Parley logs through the JDK's System.Logger,
  which is java.util.logging in Tomcat (a System.LoggerFinder in the war's WEB-INF/lib is never found).
  A source's level on the Logs page is its java.util.logging loggers' level (INFO when none is chosen).
- `history.HistoryStore` reads the history files the SMTP servers write (parley-smtp's
  `QueueHistory`), in the folder the queue's bean names; `log.LogFiles` the log files.
- `web.ApiServlet` is the JSON API under `/api` that the pages (`src/main/webapp`, plain
  JavaScript) use; `web.AdminFilter` requires a logged-in user with the ADMIN permission and a
  CSRF token for every change, and sets a strict Content-Security-Policy.

## FTP logins

The suite's FTP servers (`ftp`, `ftps`) use `FtpUserRegistry`, a parley-iam `UserRegistry` over the
users file's registry the mail servers share: the registry checks the passwords and answers every
permission check (`read`, `write`, `admin`, as parley-ftp asks them). A login is `name@domain` of one of
the suite's local domains; groups and names that would be a path don't log in. Each user's root is the
principal's `userRoot` attribute, which parley-ftp makes when the user first logs in. Set after the
server's prefix (`parley.mail.ftp` or `parley.mail.ftps`):

| Setting | What |
|---|---|
| `loginPermission` | Only users the registry gives this permission may log in (`admin`, say). Not set: every mail user of a local domain. |
| `primaryRoot` | The root of the primary domain's users, a path in the mail store's file system (`/ftp`, say). With the store in a database, FTP uses that database too. |
| `domainRoot` | The root of the other domains' users, `{domain}` and `{name}` filled in (`/ftp/{domain}`, say). |

With neither root, each user's root is their folder in the store's FTP folder (`<root>/<domain>/<name>`);
`primaryRoot` and `domainRoot` go together. For example, a server where only administrators log in, the
primary domain's with `/ftp` and the others with `/ftp/<domain>` (made when they first log in; the server makes `/ftp` when it starts):

```
parley.mail.ftp.loginPermission=admin
parley.mail.ftp.primaryRoot=/ftp
parley.mail.ftp.domainRoot=/ftp/{domain}
```

A registry that can't answer (the domains or the login permission can't be checked) gets FTP's `421`, try
again later, never a refusal.

## Logging in

Administrators are mail users with the ADMIN permission (Users page). A login goes to a parley-iam user
registry of the users file (parley-net's `FileUserRegistry`, as the mail servers read it): it checks
the password, then answers whether the user holds `admin` (permission names ignore case, so `ADMIN` and
`admin` are the same). A wrong password, an unknown user and a user without `admin` all get the same
answer. When the registry can't answer (the users file can't be read), the login gets 503 "try again
later", which isn't counted as a failed attempt. Names are matched as the file writes them (the Users
page keeps them in lower case). While no user has ADMIN, the
first page creates one. After 10 login attempts from one address in 15 minutes without success,
that address must wait (behind a reverse proxy every client has the proxy's address, so they share
that limit). A user who loses ADMIN, or is deleted, is logged out at their next request.

### Primary and domain administrators

An administrator manages its own domain, unless its domain is the primary one: then it manages every
domain. The primary domain is the first administrator's (so the first administrator's name must have
a domain, like `admin@example.com`), recorded as `parley.mail.admin.primaryDomain` (Settings > Admin)
when it is made; on an installation that had administrators before, it is the domain of the first
administrator in the users file, recorded the first time it is needed.
An administrator of the primary domain may change it (Settings > Admin) to another local domain
that has an administrator; it is never empty, so someone can always manage every domain.

1. An administrator of the primary domain uses every page, as before.
2. An administrator of another domain sees Domains (its own: DNS records and DKIM keys), Users (its
   domain's: it may make them administrators of it, and a maildrop must be under its domain's folder),
   Aliases (its domain's), and the Queue and History of mail from or to its domain (retry, delete, read).
   The Dashboard, Logs and Settings, adding or removing domains, the services and retrying the whole
   queue are the primary domain's administrators' only; the API answers 403.
3. A user with ADMIN but no domain in its name (`root`) administers nothing and can't log in here.

## Known limits

- Starting and stopping services is done one at a time: while a service stops (the SMTP queue
  waits up to 30 seconds for a delivery under way) or starts (up to 60 seconds), the other pages'
  requests wait for it. An unreachable JMX address is tried again at most every 10 seconds, each
  try waiting up to 10 seconds.
- A service started before this application saw it is taken to need a restart if one of its
  settings files changed after it started (the application can't know which settings it read).
- The Queue tab and page are the relay's queue (`parley.mail.smtp.queue`); a submission server
  given another queue folder has its own, which they don't show.

## License

Apache License 2.0.
