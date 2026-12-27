# porelo-intellij

<img src="doc/images/crazy-chicken.svg" width="350" alt="Crazy chicken - just hatched">

> **Crazy chicken - just hatched.** Interfaces, formats and even the purpose may change any day. Use it only to try ideas, never to build on.

The Porelo plugin for IntelliJ IDEA lets you review an agent's waiting work in the IDE.

- **See what waits**, **read its diff** and **approve or reject it**.
- **Nothing is checked out, built or run** on your computer.

For example, a notice says that a task's push waits; *Review* opens its diff in an editor tab, and *Approve*
brings exactly the commit that was read to where the dialog says: into your checkout, or to a forge.

It is installed from Porelo's own plugin repository in IntelliJ IDEA 2026.1 or newer, as
[Installing it](https://porelo-ai.github.io/intellij/#installing-it) says.

**Documentation: [porelo-ai.github.io/intellij](https://porelo-ai.github.io/intellij/)**, one chapter of
[all of Porelo's documentation](https://porelo-ai.github.io).

## Build

Java 25 (the pinned GraalVM); `gradlew` brings the pinned Gradle, and Gradle the IntelliJ IDEA it builds against.

    ./gradlew build          # compiled, tested, and the shared checks on the documents
    ./gradlew verifyPlugin   # the plugin verifier against every supported IntelliJ IDEA
    ./gradlew documents      # a change to documents only: the checks on the documents

How to contribute is in [CONTRIBUTING.md](CONTRIBUTING.md), and how to report a vulnerability in
[SECURITY.md](SECURITY.md).
