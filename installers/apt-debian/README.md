# Debian package

Build from the repository root, including on Windows:

```cmd
mvn -Pdeb clean verify
```

The build requires JDK 21 and Maven. The first build needs access to the configured Maven repository. The `deb` profile stages LF-terminated scripts with Ant, packages the executable Spring Boot JAR with jdeb, and verifies the archive using Java. It produces `target/aprs-packet-suite-<version>.deb` with architecture `all`. Regular Maven builds produce the JAR alone. No Linux build tools are required.

## Install

On a Debian-family system running systemd with a packaged Java 21 runtime in its configured repositories:

```sh
sudo apt install ./aprs-packet-suite-1.0.0.deb
```

On first install, debconf asks for the HTTP port (8100), database directory (`/var/lib/aprs-packet-suite/data`), log directory (`/var/log/aprs-packet-suite`), and whether to enable and start the service (yes). Noninteractive installs use these defaults or preseeded values. For example:

```sh
printf '%s\n' \
  'aprs-packet-suite aprs-packet-suite/port string 8101' \
  'aprs-packet-suite aprs-packet-suite/enable boolean false' \
  | sudo debconf-set-selections
sudo env DEBIAN_FRONTEND=noninteractive apt install ./aprs-packet-suite-1.0.0.deb
```

The package creates the `aprsps` system account and stores startup settings in `/etc/default/aprs-packet-suite`. Edit this file to change `SERVER_PORT`, `APRSPS_DB_DIR`, or `APRSPS_LOG_DIR`. If the system Java is older than 21, set `JAVA_BIN` to the Java 21 or newer executable. Restart the service after editing.

Use separate absolute paths for the database and logs. The package can create directories under existing root-owned parents that grant write access to root alone. For other custom locations, create the directories with owner `aprsps` and ensure that account can traverse their parents. Symlinked paths are unsupported. Stop the service before moving the database and preserve its ownership.

```sh
sudo systemctl enable --now aprs-packet-suite
sudo systemctl status aprs-packet-suite
sudo journalctl -u aprs-packet-suite
```

The web UI defaults to port 8100. To run in the foreground, stop the service and use `sudo -u aprsps /usr/bin/aprs-packet-suite`.

## Upgrade and remove

Install a newer `.deb` with the same `apt install ./...` command. Upgrades keep the generated configuration, database, and logs. The package restarts a previously active service and respects Debian service-start policy. Back up the database before an upgrade because Liquibase may apply schema changes at startup.

For a script-based installation, back up the database and logs and remove the old service and installation registration before installing the package. The package detects the legacy service and the `APRSPS_INSTALL_DIR` entry in `/etc/environment`. Database migration is manual. Use apt to manage the package after installing it.

```sh
sudo apt remove aprs-packet-suite
sudo apt purge aprs-packet-suite
```

Both operations preserve the database, logs, and service account. Purge also removes the generated configuration and package service state. The `.deb` can be installed directly from disk. Future releases can be installed with the same command and an updated package file.
