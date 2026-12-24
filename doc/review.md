# How a review is read and decided

How the plugin lists, reads and decides a push and a task's held items, and every case in which it refuses.
What you do with it is in [Using the plugin](using.md).

## The list of waiting pushes

- **How it stays current:** the plugin follows each machine's list of projects as the daemon streams it, and
  reads it again every minute besides, by default (see [Time limits](technical.md#time-limits)).
- **A machine that does not answer** is shown with why, never as having nothing waiting.
- **In every window:** the list is there in every project's window, whatever project is open. With no project
  open, only the notice comes, and a review opens once a project is.

## Reading a push

- **The base of the diff** is where the push and its branch last met, so the branch's later work is not shown as
  removed.
- **Far-reaching files** are the ones the daemon ranks so: a workflow, a build file, IDE settings, anything that
  runs or decides what runs. They come first and are marked.
- **A ranked file the diff does not show** is refused rather than left out, so what is approved is never more than
  what was shown.
- **A large review** that does not fit one message is read page by page to its last file, every page for the
  commit listed. A push that moves meanwhile is listed again at its new commit, never shown half.
- **A push that moved or was decided elsewhere:** its tab says so above its header within a minute, and at once
  after a decision in this IDE. *Approve* and *Reject* are disabled; a moved push is read again at its new commit,
  one decided elsewhere is closed.

## Comment threads

- **What is shown:** the owner account's threads from the command line and its tasks' replies, after their lines
  in the diff. Each note's text is plain text in a block of its own, so no text can pass as another writer's line.
- **Unsigned notes:** a task's note that no certified key of the task signed, which Porelo marks
  `porelo/unsigned: true` in the page, says *unsigned* on its writer line and, on a line of its own below it, what
  that means, in the words the held items use. The mark with any other value, or on the owner account's note,
  refuses the page as every other break of the profile does.
- **A thread at no line of the diff** - outdated, on a file the push does not change, or on lines the file does not
  have - is listed with why above the diff, never only counted.
- **All or nothing:** the threads are read whole for the commit shown or not at all. No thread is shown, and the
  reason is said in red, when:
  - a page breaks Porelo's review profile;
  - a page holds a character that could hide or reorder text;
  - a page names another push or commit;
  - the read does not end complete.

  *Approve* then asks once before it forwards.
- **Not shown yet:** a suggested replacement.

## Approving and rejecting

- **Approve** forwards exactly the commit that was shown onto the branch named, `porelo/<push>` by default. A
  branch that already holds other work is never forced; the next free name is offered.
- **Work of a task started from several addresses** goes to those source repositories alone, since its checkout is one
  Porelo made. The notice then names each source with its branch and address, or that nothing changed there, and the
  files no repository got; it is a warning when files were left out.
- **Reject** asks why, and that reason reaches the task that pushed it. It drops exactly the commit that was
  shown.
- **A push that moved** since it was shown is neither forwarded nor dropped: the approval or rejection is refused,
  and the push is shown again to be read.
- **Timing:** an approval or rejection waits longer than other answers, since the daemon then pushes to the forge
  (see [Time limits](technical.md#time-limits)).

## Held items

### What is held

- Each comment or reply a task reviewing a pull request makes, and each thread it marks resolved.
- Each comment from the forge that a check withheld from the task.

The plugin follows each machine's list of tasks as the daemon streams it, and reads the items again whenever a
count moves. Holds the daemon cannot read are named below the list, never shown as holding none.

### What an item shows

| Part | Shown |
|---|---|
| Text | exactly, as plain text, never as Markdown or links |
| Where it goes | the file, side and lines a comment stands on, or the thread a reply answers |
| Replacement | any replacement a comment proposes for those lines, exactly |
| Origin | the commit it was held for, its place, its run and when it was held |
| Writer | for an item that came in, the forge account that wrote it |

- **A resolve** has no text: its row and its details say *Resolve thread* and the thread's id.
- **Incomplete items:** a comment, reply or resolve without all of the above is refused rather than shown in part.
- **An unknown operation** is listed by its word beside the others, with its decisions withheld until the plugin is
  updated, so nothing held is hidden and nothing is decided unseen.
- **Unsigned items:** an item no certified key of its task signed - a reviewing task's comment off a host - is
  marked *unsigned* on its row and above its text. A mark the plugin does not know yet is shown by its word, never
  dropped.

### Deciding an item

- **Each item is decided alone.** One going out is *Released* to the forge or *Refused*; the task sees in its next
  run that a refused one never went out. One that came in is *Passed* to the task or *Dismissed*.
- **The decision carries the digest of the text shown**, so an item that changed since is not decided.
- **A refusal is said in words:** the item changed, was already decided, is no longer held, or lapsed with its run.
- The list is read again after every decision. Nothing here starts a run.

## Open in a project

- **When it is offered:** a project open in an IntelliJ window is a clone whose remote names the repository the
  gate forwards to. Work that stays on the machine, with no upstream, is offered no project.
- **What it writes:** the ref `porelo/<push>`, the one thing the plugin writes into a repository of yours, and only
  when you choose it. The checked-out branch, the index and the working tree stay as they are, uncommitted changes
  included.
- **Afterwards:** once the push is approved or rejected the ref is deleted again. After an approval the plugin
  fetches that remote, so the forwarded commit is there without a fetch of yours.
