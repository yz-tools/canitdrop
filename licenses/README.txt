The licenses in canitdrop.jar
=============================
The tool Can It Drop? has the MIT license. The text is in the file LICENSE.

The tool uses the database driver MariaDB Connector/J 3.5.11. The driver is inside the same file.

Copyright (c) 2012-2014 Monty Program Ab
Copyright (c) 2015-2026 MariaDB plc
Copyright (c) 2015-2023 MariaDB Corporation Ab

The driver, and the use of it in this tool, are covered by the GNU Lesser General Public License
(LGPL), version 2.1 or later. The full text is in LGPL-2.1.txt, next to this file.

A small part of the driver comes from EdDSA-Java by str4d. That part has no conditions (CC0 1.0):
https://creativecommons.org/publicdomain/zero/1.0/

The driver was not changed. Only two files that describe its own .jar file were left out:
META-INF/MANIFEST.MF and META-INF/versions/9/module-info.class.

The source code of the driver is on the download page of the tool, and here:
https://github.com/mariadb-corporation/mariadb-connector-j/tree/3.5.11

You may use another version of the driver. A .jar file is a normal zip file, so you can replace
the files of the driver in it. They are in org/mariadb/jdbc and META-INF. Three files next to them
belong to the driver too: deprecated.properties, driver.properties and mariadb.properties.
