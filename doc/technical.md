# How it reaches the machines

How the plugin reaches each machine, where it keeps what it reads, and how long it waits. What a review shows and
refuses is in [How a review is read and decided](review.md).

## Which machines

- **The machines in porelo-connections' list**, `porelo-connections/connections.json` in the XDG configuration
  directory (`$XDG_CONFIG_HOME`; `%APPDATA%` on Windows), which the plugin reads through porelo-connections and never
  writes. Another Porelo program that keeps the same list shares it.
- **On Linux, this computer's daemon**, whether the list names it or not.
- **A host**, reached like any machine elsewhere.

## How each is reached

| Machine | From Linux | From Windows |
|---|---|---|
| This computer's daemon | its socket | - |
| A machine over ssh | a tunnel of the plugin's own to its daemon's socket | Windows' own `ssh.exe`, which runs `porelo daemon connect` there for each connection |
| A WSL 2 distribution | - | `wsl.exe` and `porelo daemon connect`, with no ssh and no port opened |

- **On Windows**, the key is the one in Windows' OpenSSH Authentication Agent. A WSL 2 distribution is reached only
  while it runs: the plugin never starts one that is stopped.
- **How it is tested:** the ssh way is checked on GitHub's Windows runner once a night when main moved, by hand, and before every
  release; the WSL way is untested
  on a Windows machine, built and tested on Linux against stand-ins only.
- **A tunnel ends with the IDE** however the IDE ends, killed or crashed too, and even while another program the IDE
  started still holds the IDE's end of the tunnel's pipe, so the next start reaches the machine again.

## Only as the host card says

A machine elsewhere is reached only through the ssh configuration written from its host card beside the list:
`porelo-connections/ssh/<host>.conf`, with the card's host key pinned in `<host>.conf.known_hosts`.

- **That configuration is the only one ssh reads**, for the tunnel and for every fetch of a review. Neither your
  own SSH configuration, your known hosts nor an ssh you named for git can lead it to another machine.
- **A host whose configuration is missing** is listed as not reached, naming the file.
- **A host that answers with another key** than its card names is refused.

## The cache

A review is fetched into the plugin's own cache, `porelo-intellij` under `$XDG_CACHE_HOME`, by default the cache
folder in your home directory: one repository with no working tree for each gate.

## Time limits

The plugin's waits follow four factors that Porelo's `config.yml` sets on each machine, under `limits:`. The
machine's daemon answers them once per connection.

| Factor | Scales |
|---|---|
| `services` | how long an answer from the daemon may take (30 seconds; an approval or rejection 10 minutes times the larger of `services` and `machines`, since the daemon then pushes to the forge) and how long a fetch may take |
| `machines` | how long a tunnel, relay or WSL bridge may take to start and to end |
| `polling` | how often every machine is read |
| `retries` | how often a read that got no answer is tried again and the waits between, the wait before a stream that ended is opened again, and how long a machine that does not answer is paused |

- **Before the daemon can be asked:** a tunnel, relay or bridge starts, and its first answer is waited on, with the
  factors last read from that machine, or all four at 1.0 before the first. One kept open keeps those until it
  drops and is raised again.
- **Across machines:** every machine is read as seldom as the largest `polling` factor among the listed machines
  asks. A fetch into your own repository, which comes from no one machine, waits by their largest `services`
  factor.
- **A machine that gives no answer to five calls in a row** is paused for a minute: nothing is sent to it, a decision
  included, then one call; its answer ends the pause. A refusal is an answer and never pauses a machine.
- **A daemon that answers no limits line** naming all four factors is not read.

## Names for end-to-end tests

Every control an end-to-end test acts on or reads carries a fixed name, so a test drives the plugin through
JetBrains' IDE Starter and its Driver without searching for visible words. The names below and the two action ids
are a contract with porelo-journeys: either side changes them only after both agreed.

- **The name is the Swing component's name** (`Component.getName()`), which the Driver's XPath reads as `@name`:
  `//div[@name='porelo.held.tree']`. The accessible name stays words, which screen readers read.
- **Each name is `porelo.<view>.<control>`**, in lower camel case after the prefix. It never follows the visible
  text, the IDE's language or the layout.
- **A name marked as repeating stands once for each item**: a held item's decision buttons, one fetch button per
  open project, and each note of a thread. Every other name stands once in its view.
- **A tab is chosen by an action**, `Porelo.ShowWaiting` or `Porelo.ShowHeld`, which opens the tool window at the
  tab that holds that panel, never by the tab's title. Only the selected tab's controls are in the Swing tree.
- **A tree's rows are data, not controls**: a test finds a push or a held item by the texts it made itself (a push's
  name, an item's text) among the tree's texts. A push's row starts with its name, and the
  mark of weaker protection follows it.
- **The decision buttons of a held item** exist only while the item is chosen, and only the decisions its direction
  offers: release and refuse for an outgoing item, pass and dismiss for an incoming one. An item that may stand at
  the forge already offers refuse alone.

| View | Name | What it is | Repeats |
|---|---|---|---|
| Waiting tab | `porelo.waiting` | the tab's panel | |
| | `porelo.waiting.tree` | the tree of waiting pushes | |
| | `porelo.waiting.state` | the line that says which machines did not answer | |
| | `porelo.waiting.readAgain` | the toolbar button Read Again | |
| | `porelo.waiting.byMachine` | the toolbar button Group by Machine | |
| Held tab | `porelo.held` | the tab's panel | |
| | `porelo.held.tree` | the tree of held items | |
| | `porelo.held.facts` | the chosen item's facts, or the hint to choose one | |
| | `porelo.held.text` | the chosen item's exact text | |
| | `porelo.held.replaces` | what the proposed replacement replaces | |
| | `porelo.held.suggestion` | the proposed replacement | |
| | `porelo.held.state` | what the last decision came to, and which machines did not answer | |
| | `porelo.held.readAgain` | the toolbar button Read Again | |
| | `porelo.held.release` | the button Release | yes |
| | `porelo.held.refuse` | the button Refuse | yes |
| | `porelo.held.pass` | the button Pass | yes |
| | `porelo.held.dismiss` | the button Dismiss | yes |
| | `porelo.held.edit` | the button Edit | yes |
| | `porelo.held.save` | the button Save, while the text is changed | yes |
| | `porelo.held.cancel` | the button Cancel, while the text is changed | yes |
| Review | `porelo.review` | the review's editor | |
| | `porelo.review.files` | the tree of changed files | |
| | `porelo.review.diff` | the diff of the chosen file | |
| | `porelo.review.header` | what the push is, and what its task was asked | |
| | `porelo.review.moved` | the warning that the push moved to another commit, hidden until it did | |
| | `porelo.review.movedReadAgain` | that warning's link Read Again | |
| | `porelo.review.gone` | the warning that the push was decided elsewhere, hidden until it was | |
| | `porelo.review.goneClose` | that warning's link Close | |
| | `porelo.review.unread` | the warning that the threads could not be read, shown only then | |
| | `porelo.review.unplaced` | the threads that stand at no line, shown only when there are some | |
| | `porelo.review.approve` | the toolbar button Approve | |
| | `porelo.review.reject` | the toolbar button Reject | |
| | `porelo.review.readAgain` | the toolbar button Read Again | |
| | `porelo.review.fetchInto` | the toolbar button that fetches the push into an open project | yes |
| Thread | `porelo.thread.who` | who wrote a note | yes |
| | `porelo.thread.mark` | what Porelo marks about a note | yes |
| | `porelo.thread.text` | what a note says | yes |
| Approve dialog | `porelo.approve.question` | the question | |
| | `porelo.approve.branch` | the branch to approve onto, for work that goes to a forge and after a refused branch | |
| | `porelo.approve.ok` | the button OK | |
| | `porelo.approve.cancel` | the button Cancel | |
| Approve dialog without a branch field | `porelo.approveNoBranch.question` | the question, for work that goes into a checkout or to its sources | |
| | `porelo.approveNoBranch.ok` | the button Approve | |
| | `porelo.approveNoBranch.cancel` | the button Cancel | |
| Reject dialog | `porelo.reject.question` | the question | |
| | `porelo.reject.reason` | the reason the task is told | |
| | `porelo.reject.ok` | the button OK | |
| | `porelo.reject.cancel` | the button Cancel | |
| Approving unread threads | `porelo.approveUnread.question` | the question before approving a push whose threads could not be read | |
| | `porelo.approveUnread.yes` | the button Yes | |
| | `porelo.approveUnread.no` | the button No | |
