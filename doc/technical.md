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
| `services` | how long an answer from the daemon may take (30 seconds; an approval or rejection 10 minutes, since the daemon then pushes to the forge) and how long a fetch may take |
| `machines` | how long a tunnel, relay or WSL bridge may take to start and to end |
| `polling` | how often every machine is read |
| `retries` | the pause before a stream that ended is opened again |

- **Before the daemon can be asked:** a tunnel, relay or bridge starts, and its first answer is waited on, with the
  factors last read from that machine, or all four at 1.0 before the first. One kept open keeps those until it
  drops and is raised again.
- **Across machines:** every machine is read as seldom as the largest `polling` factor among the listed machines
  asks. A fetch into your own repository, which comes from no one machine, waits by their largest `services`
  factor.
- **A daemon that answers no limits line** naming all four factors is not read.
