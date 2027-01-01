# How a review is read and decided

How the plugin lists, reads and decides a push and a task's held items, and every case in which it refuses.
What you do with it is in [Using the plugin](using.md).

## The list of waiting pushes

- **How it stays current:** the plugin follows each machine's list of projects as the daemon streams it, and
  reads it again every minute besides, by default (see [Time limits](technical.md#time-limits)).
- **A machine that does not answer** is shown with why, never as having nothing waiting.
- **In every window:** the list is there in every project's window, whatever project is open. With no project
  open, only the notice comes, and a review opens once a project is.

## Work of a task with weaker protection

- **The daemon alone says whether a task counts as weaker**, which runtime it ran under and which protections it
  lacked; the plugin holds no rule of its own. A push and an item that goes out carry it as it stood when they arrived,
  so it is still shown once the task is gone.
- **The full words** name the runtime and say one sentence for each missing protection. They stand in the notices, the
  review's header, the *Approve* dialog before it asks for a branch, and a held item's details. A row has the short mark
  *⚠ weaker protection* and the full words in its tooltip; a task's note says *weaker protection* on its writer line.
- **What the daemon leaves out counts against the task:** without a runtime, no protection is called certain. A
  runtime or protection the plugin does not know is shown by the daemon's word, on one line and cut after 64
  characters.
- **The row of a task that holds items** says what one of its items recorded as weaker, otherwise what the daemon's
  list of tasks says now, so it never says less than its items.
- **An item that came from the forge** was written by no task and has no mark of its own.

## Reading a push

- **The base of the diff** is where the push and the commit the daemon read it against last met, so the later work of
  the push's branch is not shown as removed. The header names the branch the daemon read that commit from, whatever
  branch the checkout stands on by now; where the daemon names none, it names the commit alone. A push the daemon
  reads as a whole history shows every file it holds.
- **A base that cannot be fetched**, because the branch was rewritten or removed since, is said and the review does not
  open; the push is never compared with another commit instead.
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
- **Notes of a task with weaker protection:** a task's note that Porelo marks `porelo/weaker: true` says *weaker
  protection* on its writer line. The same rules hold for this mark's value and place as for the unsigned one.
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

- **Approve** takes exactly the commit that was shown, and says before and after where it goes, as the daemon names it:

  | Goes to | The dialog | The notice |
  |---|---|---|
  | the checkout the task was started in | names its path and the branch, `porelo/<task>` unless the start named another, and says that you push; it asks for no branch | names the path and the branch, and never a pull request the gate opened |
  | the central forge | names its address and asks for the branch | names the branch, the address and any pull request opened |
  | the task's source repositories | says so and asks for no branch | names each source |

  A target of a kind the plugin does not know is shown by its address, and one the daemon does not name is said as not
  known.
- **The branch offered** is the one the daemon takes when none is named: the branch of the pull request the task goes
  on in, else the one recorded at its start, else `porelo/<task>`. Where the daemon would not choose one,
  `porelo/<push>` is offered.
- **Work at a pull request that comes into a checkout** comes as `porelo/<task>` too. The dialog and the notice name
  the pull request's branch to push it to, with its owner, or the pull request's address where the forge does not say
  the branch.
- **A branch that already holds other work** is never forced: the reason is said and the next free name is offered.
- **A branch that is checked out** in the checkout or one of its worktrees is never written. The dialog asks again and
  offers the same name, for when you have checked out another branch there.
- **A branch that moved at the forge**, one that was there before the task or a pull request's, is said, and no other
  name is offered, since the work would miss its branch. The review stays open.
- **Work of a task started from several addresses** goes to those source repositories alone, since its checkout is one
  Porelo made. The notice then names each source with its branch and address, or that nothing changed there, and the
  files no repository got; it is a warning when files were left out.
- **Reject** asks why, and that reason reaches the task that pushed it. It drops exactly the commit that was
  shown.
- **A push that moved** since it was shown is neither forwarded nor dropped: the approval or rejection is refused,
  and the push is shown again to be read.
- **Timing:** an approval or rejection waits longer than other answers, since the daemon may then push to a
  forge (see [Time limits](technical.md#time-limits)).

## Held items

### What is held

- Each comment or reply a task reviewing a pull request makes, and each thread it marks resolved.
- Each comment from the forge that a check withheld from the task.

The plugin follows each machine's list of tasks as the daemon streams it, and reads the items again whenever a
count or the daemon's revision of a task's list changes. Holds the daemon cannot read are named below the list, never shown as holding none.

### What an item shows

| Part | Shown |
|---|---|
| Text | exactly, as plain text, never as Markdown or links |
| Where it goes | the file, side and lines a comment stands on, or the thread a reply answers |
| Replacement | any replacement a comment proposes for those lines, exactly |
| Origin | the commit it was held for, its place, its run and when it was held |
| Writer | for an item that came in, the forge account that wrote it |
| Protection | for an item that goes out, what its task lacked, when it counts as weaker |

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
- **A released item that did not arrive** is listed again, with why:
  - *not delivered*: nothing was written, and it may be released, edited or refused again. A reason the plugin does
    not know is shown by the daemon's word.
  - *may have been delivered*: it was sent and no answer came, or it ended in a way the plugin does not know. It is
    never released or edited a second time; *Refuse* takes it off the list, leaves the forge as it is and tells the
    task nothing.
- The list is read again after every decision. Nothing here starts a run.

### Changing an item's text

- **What can be changed** is the text of a comment or reply that goes out. Its file, side, lines, thread and
  replacement stay, and an item that came in or a resolve has no *Edit*.
- **While the text is changed** the list and the decisions are off, and a refresh of the list keeps what you typed. If
  the item is decided elsewhere or lapses meanwhile, the change ends and a line says that it was not saved.
- **A save carries the digest of the text shown when the change began**, so a text changed elsewhere since is not
  overwritten. The item then has a new digest and still waits: it is released as any other.
- **A refused text** is said by the rule or the limit it breaks, and what you typed stays.
- **An item whose text was changed**, here or on the command line, says *Edited by you* below its direction, so it is
  not taken for the task's own words.

## Open in a project

- **When it is offered:** a project open in an IntelliJ window is the checkout the push goes into, found by its path
  with links followed, or, for work that goes to the central forge, a clone whose remote names that forge's address. A
  checkout is found only where the daemon is on this computer or in a WSL distribution of it; one on a machine reached
  over ssh is offered no project, nor is work that goes to its source repositories.
- **What it writes:** the ref `refs/remotes/porelo/<push>`, the one thing the plugin writes into a repository of yours, and only
  when you choose it. The checked-out branch, the index and the working tree stay as they are, uncommitted changes
  included.
- **Afterwards:** once the push is approved or rejected the ref is deleted again. After an approval the plugin
  fetches the remote that names the forge, so the forwarded commit is there without a fetch of yours. The checkout the
  push went into has the commit already, and nothing is fetched there.
