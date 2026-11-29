# How it reaches the machines

How the plugin reaches each machine, where it keeps what it reads, and how long it waits.

## Windows

On Windows the plugin reaches Porelo in a running WSL 2 distribution the interface lists, through `wsl.exe` and
`porelo daemon connect`, with no ssh and no port opened; it never starts a distribution that is stopped. A machine
over ssh it reaches through Windows' own `ssh.exe`, with the key in Windows' OpenSSH Authentication Agent, which runs
`porelo daemon connect` there for each connection. The ssh way is checked on GitHub's Windows runner on every change;
the WSL way is untested on a Windows machine, built and tested on Linux against stand-ins only.

## The machines and the cache

The plugin reaches the machines the Porelo interface lists in its own settings, which it reads and never writes, and,
on Linux, this computer's daemon whether the list names it or not. A machine elsewhere is reached through a tunnel over ssh,
from Windows through its own `ssh.exe`, and only as its host card says: through the ssh configuration the interface
writes from the card, `porelo/ssh/<host>.conf` beside its settings, with the card's host key pinned in
`<host>.conf.known_hosts`. A server the interface set up or took from a host card is reached the same way: on Linux
through a tunnel of the plugin's own to its daemon's socket, from Windows through `porelo daemon connect` there. That
configuration is the only one ssh reads for it, for the tunnel and for every fetch of a review, so neither your own SSH configuration, your known hosts nor an ssh you named for git can lead it to another
machine. A host whose configuration is missing is listed as not reached, naming the file; a host that answers with
another key than its card names is refused. A WSL 2 distribution on Windows is reached through `porelo daemon
connect`. A review is fetched into the plugin's own cache, `porelo-intellij` under `$XDG_CACHE_HOME`, by default the cache folder in your home directory,
one repository with no working tree for each gate. A tunnel ends with the IDE however the IDE ends, killed or
crashed too, so the next start reaches the machine again.

## Time limits

The plugin's waits follow the four factors Porelo's `config.yml` sets on each machine, under `limits:`, which that
machine's daemon answers once per connection: `services` for how long an answer from the daemon (30 seconds, an
approval or rejection 10 minutes, since the daemon then pushes to the forge) and a fetch may take,
`machines` for how long a tunnel, relay or WSL bridge may take to start and to end, `polling` for how often every
machine is read, and `retries` for the pause before a stream that ended is opened again. A tunnel, relay or bridge
starts, and the first answer is waited on, before the daemon can be asked, so they follow the factors last read from
that machine, or all four at 1.0 before the first; one kept open keeps those until it drops and is raised again.
Every machine is read as seldom as the largest `polling` factor among the machines listed asks, and a fetch into your
own repository, which comes from no one machine, waits by their largest `services` factor. A daemon that answers no
limits line naming all four factors is not read.

