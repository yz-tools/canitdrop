<img src="logo.png" width="120" alt="Logo: a database with the face of a robot">

# Can It Drop?

**What could your AI do to your database?** This small free tool tells you in one line.

You gave an AI a login for your database, for example through an MCP server (a program that connects the two), so it can answer questions about your data. Could it also change or delete that data? This tool logs in the way your AI does, looks at what the login may do, and tells you. It changes nothing.

```
What your AI can do with this login
-----------------------------------
[DANGER] Your AI can change and delete data.
```

Is that too much? Then the tool can write the commands for a safer login, one that can only read the tables you choose.

Is your AI already set to read-only? Check the login too. In 2026, people reported commands that got past such a setting ([one report](https://github.com/benborla/mcp-server-mysql/issues/168)). A login that can only read is safer, because then the database itself says no.

The tool works with MySQL and MariaDB. XAMPP has MariaDB inside, so it works there too. (DROP is the database command that deletes a whole table.)

## What you need

- **Java 17 or newer**, for free from https://adoptium.net. Java from java.com is too old. To see which one you have, type `java -version` in a terminal window.
- **The login that your AI uses.** Look in the settings of your AI, for example at `MYSQL_USER`.

Only check databases that you own or have permission to check.

## Start it

1. Download `canitdrop.jar` from the [download page](../../releases). Your browser may warn you, because a .jar file is a program.
2. Put it on the computer where your AI runs. On another computer the answer can be different.
3. Open a terminal window in the folder of the file. On Windows 11: right-click an empty place in the folder and choose "Open in Terminal".
4. Type this line and press Enter:

   ```
   java -jar canitdrop.jar
   ```

5. Answer the questions. For the host and the port, you can often just press Enter. You do not see your password while you type it.

If it does not start:

| You see | Do this |
|---|---|
| The window does not know `java` | Install Java, then open a new terminal window |
| "This tool needs Java 17 or newer" | Install a newer Java, then open a new terminal window |
| "Unable to access jarfile" | You are in another folder. Type the whole path: `java -jar "C:\...\canitdrop.jar"` |

## What the answer means

| Answer | Meaning |
|---|---|
| DANGER | Your AI can change or delete data, or it even has admin powers |
| CHECK BY HAND | Your AI may be able to do more than the tool can see. The tool says what is unclear |
| WARNING | The tool found no way to change or delete data. But your AI can do more than it may need, such as add data or read a whole database |
| INFO | The tool found no way to change data. Your AI may still show what it reads to the wrong person |

A whole example, with a made-up shop: [sample-ai-report.txt](sample-ai-report.txt)

## Can you trust this tool?

It asks for a database password, so that is a fair question.

- It only connects to the database that you type.
- It does not save your password, and it does not write any files.
- It does not change your data. It uses a read-only connection, and only asks the database what the login may do.
- The connection is encrypted if your database offers that. But the tool does not check the certificate, so it cannot tell if another computer pretends to be your database. If your database is on another computer, only use the tool in a network that you trust.
- You can read all the code on this page, and the tests too.
- The MariaDB Foundation has it on its list of tools, the [MariaDB Server Ecosystem Hub](https://ecohub.mariadb.org/ai-application-development/can-it-drop). That is a list, not a security check.

## What it can miss

INFO is not a promise that everything is safe.

- The tool only checks the login that you type. If your AI can find another login, for example in a file on your computer, it can use that one too.
- In rare cases it does not see a right that comes from a second account with the same name.
- It does not see if reading a view (a saved question) writes a file on the database computer.
- It cannot log in with `sha256_password`, an old way to log in that some MySQL accounts have.
- A database can also take a right away: MariaDB with DENY (from version 13.1), and MySQL with the setting `partial_revokes`. The tool does not count that, so then its answer can be too strict.
- It is tested on Windows, Linux and a Mac, with Java 17, 21, 25 and 26. The databases in those tests were MySQL 5.7, 8.0, 8.4, 9.7 and 26.10, and MariaDB 10.4, 10.6, 10.11, 11.4, 11.8, 12.3 and 13.1 (not every combination). Other versions are not tested.
- It does not work with other databases, such as PostgreSQL, SQL Server or SQLite.

So always keep a good backup.

## Extra: the other accounts

At the end, the tool can also check all other accounts of your database. That needs an admin login, such as root. It looks for:

- accounts without a password
- accounts with more access than they may need
- admin accounts that can log in from other computers

On Linux, `root` often has no password and only works on the computer itself. The tool cannot use it then, so you need another admin login.

Some admin accounts belong to the system itself, such as `debian-sys-maint` on Ubuntu, and `mysql` with MariaDB on Linux. The tool tells you to leave those alone. On a Mac, Homebrew makes an admin account for MariaDB with your own name, and that is normal too. A hosting company can also have its own admin accounts, and the tool does not know those. So ask the company before you change an account that you do not know.

## A problem or an idea?

Tell me under [Issues](../../issues), with the version from the first line on your screen. Do not put a password or your own report there, because everyone can read it.

Did the tool tell you something new? Please answer [this question](../../issues/1) with 👍 or 👎.

Did you find a security hole in the tool? Please [tell me in private](../../security/advisories/new), so that nobody can use it before I repair it.

You need a GitHub account for all of this.

## Make the file yourself

You need a JDK, version 17 or newer. Type this in the folder of the code:

```
java MakeOneFile.java
```

## License

- This tool: MIT, see [LICENSE](LICENSE).
- Inside the file is the database driver MariaDB Connector/J 3.5.11. The driver and its use here are covered by the LGPL, version 2.1 or later: [LGPL-2.1.txt](licenses/LGPL-2.1.txt). The source code of the driver is next to the download: mariadb-connector-j-3.5.11.zip.
- MySQL and Java are trademarks of Oracle. MariaDB is a trademark of MariaDB plc. These companies did not make or approve this tool.
- An AI (Claude) wrote most of the code, and tested it on practice databases.
