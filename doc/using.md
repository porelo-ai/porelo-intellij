# Using the plugin

What you do in the IDE, from seeing a waiting push to deciding what a task holds.

In detail: [How a review is read and decided](review.md) and [How it reaches the machines](technical.md).

## See what waits

You want to know whether an agent has work for you.

1. Open the *Porelo* tool window.
2. It lists every push that waits at the gates of the machines you reach, by project and repository, newest
   first. Each push says how many of its files reach far, such as a workflow or a build file.

A new push also shows up as a notice within seconds. A machine that does not answer is said below the list, with the
reason, and what it listed last stays, marked. One that gives no answer several times in a row is paused for a minute,
then asked again by itself; *Read Again* asks it at once. The other machines are read meanwhile.

A row marked *⚠ weaker protection* is work of a task that ran with less protection than Porelo's own. Point at the row
to read what was missing. The notice, the review's header and the *Approve* dialog say the same words, and so do the row
and the details of what such a task holds for you. Nothing is blocked: weigh it before you decide.

## Read a push

You want to see what the agent changed.

1. Click *Review* in the notice, or click the push in the tool window.
2. The push opens as an editor tab: the changed files on the left, IntelliJ's diff of the selected file on the
   right.
3. Far-reaching files come first and are marked.

The diff shows only the push's own work, not later work on its branch. *Read Again* reads the push anew. If the
push moves or is decided elsewhere, the tab says so and *Approve* and *Reject* are disabled.

## Read the comments on a push

You want to see what was said about a push.

- Comments from the owner account (written with `porelo gate comment`) and replies from tasks stand below their
  lines in the diff.
- Each note names its writer: *owner account* or *task <name>*, *unsigned* when no certified key of its task signed
  it, *weaker protection* when the task ran with less protection than Porelo's own, and *resolved* once its thread is.
- A comment that fits no line of the diff is listed above the diff, with the reason.

If the comments cannot be read safely, none are shown and a red line says why. *Approve* then asks once before it
goes on.

## Approve or reject a push

You want to accept the agent's work, or send it back.

- **Approve**: the dialog says where the commit you read goes.
  - Into a checkout: the work comes as a branch, `porelo/<task>` unless the task's start named another. Nothing is
    pushed: you push it from there. For work at a pull request the dialog and the notice name the branch to push it to.
  - To the central forge: the work is forwarded to the address named, onto the branch the daemon would take, or one you
    name. The work of a task started in a project goes there, also when it was started from a checkout.
  - To its source repositories: each gets its own part of the work.

  If the branch already holds other work, or is checked out in the checkout, the plugin says so and asks you for
  another. If a branch that was there before the task has moved at the forge, nothing is forwarded: reject the push
  with that reason, so the task brings its work up to date.
- **Reject**: the plugin asks why, and the task that pushed sees your reason.

If the push moved since you read it, *Approve* and *Reject* are refused and the push is shown again.

## Decide what a reviewing task holds

You want to check what a task reviewing a pull request would write to the forge.

1. Open the *Held* tab in the *Porelo* tool window. It lists the held items by machine and task.
2. Choose an item. Its exact text appears, with where it would go: the file and lines, or the thread it answers.
   For a comment, the editor area shows its file before and after the change, with the comment's lines in yellow.
   A bubble in the gutter marks every held comment on that file, with a number where several start on one line. Click
   it to choose the comment, and again for the next one there.
3. Decide it on its own:
   - an item going out: *Release* it to the forge, or *Refuse* it;
   - a forge comment held back from the task: *Pass* it to the task, or *Dismiss* it.

To change the words of a comment or reply that goes out, choose *Edit*, change the text and *Save* it. Nothing is sent
by that: *Release* it afterwards. Its file and lines stay. An item whose text you changed says so above it.

A released item that did not arrive comes back to the list and says why above its text:

- **Not delivered:** nothing was written at the forge. Release it again, edit it or refuse it. For a comment on
  more lines than the forge takes, only *Refuse* helps, since an edit changes only the text; the agent can write it
  again on fewer lines.
- **May have been delivered:** it was sent, but no answer came. Look at the forge first. *Refuse* only takes it off
  the list and removes nothing at the forge.

A task writes nothing to the forge on its own: its comments, replies and resolved threads all wait here. A notice
says when a task holds more than before. An item marked *unsigned* was not signed by the task's key: release it only
if you trust what the task wrote.

## Look at a push in your own project

You want to read the push beside your own code, with the IDE's navigation and search.

1. Choose *Open in <project>* in the notice or the review. It is offered when a project open in IntelliJ is the
   checkout the push goes into, or a clone of the repository it goes to.
2. That window comes forward with the push fetched as the ref `refs/remotes/porelo/<push>`.

Your checked-out branch, index and working tree stay as they are. The ref goes away once the push is approved or
rejected. Read the push there, but do not build it or run its tests before you approve it.

## What it does not do

- **It never checks out a waiting push.** It reads it from a cache of its own with no working tree, so there is
  nothing the IDE could open as a project, import, build or run; *Open in* a project writes a ref, never a file.
- **It stores no credential.** It reaches a machine with the key in your own ssh agent.
