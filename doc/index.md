# IntelliJ plugin

The Porelo plugin for IntelliJ IDEA lets you review an agent's waiting work in the IDE you know, as you would a
colleague's change.

- **See what waits** at Porelo's gate on the machines you reach.
- **Read its diff** in IntelliJ's own diff windows.
- **Approve or reject it** from the review itself.
- **Nothing the agent wrote is checked out, built or run** on your computer.

For example: a task fixes a failing test and pushes its branch. Within seconds a notice in the IDE says that a push
waits. *Review* opens it as an editor tab, with the changed files on the left, a changed workflow among them marked
as far-reaching, and IntelliJ's diff of each on the right. You read it, choose *Approve*, and the commit you
read comes into the checkout the task was started in, as the branch `porelo/<task>`, for you to push; the work
of a task started in a project goes to the project's central forge. *Reject* would ask why and pass that reason back to the task.

What the tool window lists and what each action does is in [Using the plugin](using.md).

## Installing it

The plugin is installed from Porelo's own plugin repository, in IntelliJ IDEA 2026.1 or newer:

1. Open *Settings*, then *Plugins*, click the gear icon, and choose *Manage Plugin Repositories*.
2. Add the repository URL
   `https://fuinorg.jfrog.io/artifactory/porelo-dist-intellij/snapshots/latest/updatePlugins.xml`.
3. On the *Marketplace* tab, search for *Porelo*, install it, and restart the IDE if it asks.

Each snapshot the Build publishes carries its run number in its version, so a newer one is offered as an update
there.

## How it works

The plugin speaks to the Porelo daemon of each machine in porelo-connections' list, on Linux this computer's own
too: over a tunnel through ssh, pinned to the host key on the machine's host card, and on Windows to a running
WSL 2 distribution through `wsl.exe`. It fetches each review into a cache of its own with no working tree, stores no
credential, and waits as long as each machine's `config.yml` allows. The details are in
[How it reaches the machines](technical.md), and why it was built this way in
[Decisions](https://github.com/porelo-ai/porelo-intellij/blob/main/doc/decisions.md).
