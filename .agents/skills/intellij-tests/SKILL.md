---
name: intellij-tests
description: porelo-intellij's test tasks: documents, live tests against a real daemon with their PORELO_LIVE_* variables, and the windows-ssh tests of the Windows workflow. Use before writing or running tests, or handing over a change to how the plugin speaks to a daemon.
---

# intellij-tests

## The tests

- **The checks on the documents run alone, as `./gradlew documents`**; no test of this repository reads a document.
- **The tests tagged `live` and `windows-ssh` lie in their own source set, `src/liveTest`**, which `./gradlew build`
  never compiles; they use the unit tests' helpers, and `./gradlew compileLiveTestJava` compiles them.
- **The tests tagged `live` run against a real daemon, as `./gradlew liveTest`, never in the build**: a machine
  with a task that pushed, named by `PORELO_LIVE_HOST`, `PORELO_LIVE_SOCKET`, `PORELO_LIVE_TASK`, `PORELO_LIVE_COMMIT`
  and `PORELO_LIVE_SSH_CONFIG`, `PORELO_LIVE_FILES` for a push of more files than one message holds,
  `PORELO_LIVE_LIMITS` for the limits line the daemon's `config.yml` gives (a push that large may need
  `services` above 1.0 on a slow machine),
  `PORELO_LIVE_SECOND_HOST` and `PORELO_LIVE_SECOND_SOCKET` for a second machine, a host of the same ssh
  configuration, whose daemon the test stops and starts, `PORELO_LIVE_CUT_TASK` for a task whose push is approved over
  a connection that is cut (it may be forwarded, so it is set up anew for each run),
  `PORELO_LIVE_FREE_BRANCH` for the taken-branch test, `PORELO_LIVE_SOURCES_TASK` for a task first started from two
  addresses (the test releases its push, so it is set up anew for each run), `PORELO_LIVE_CHECKOUT` and
  `PORELO_LIVE_CHECKOUT_TASK` for a task started in a checkout whose origin is a bare repository beside it (the test
  approves its push into the checkout, so it is set up anew for each run), `PORELO_LIVE_HELD_TASK` for a task
  whose run holds an outgoing comment (the test reads its file and refuses it, so it is set up anew for each run), `PORELO_LIVE_UNDELIVERED_TASK`
  for a task whose held comment the forge refuses and, once a held text says `lose the answer`, never answers (the test
  takes it off the list, so it is set up anew too), `PORELO_LIVE_BINARY_TASK`,
  `PORELO_LIVE_BINARY_COMMIT` and `PORELO_LIVE_BINARY_FILE` for a push that changes a binary file (the test rejects
  it, so it is set up anew too), `PORELO_LIVE_RESCUED_TASK` and `PORELO_LIVE_RESCUED_REJECT_TASK` for two tasks
  removed with `--rescue` (the test approves the first one's work into the checkout and rejects the second one's, so
  both are set up anew for each run), `PORELO_LIVE_BASE_TASKS` for tasks from several branches, apart by commas, that
  each have a push waiting (the test only reads them), and `PORELO_LIVE_WSL`,
  `PORELO_LIVE_WSL_DISTRIBUTION` and `PORELO_LIVE_PROJECT` for the WSL bridge, and `PORELO_LIVE_HOLD_MINUTES` and
  `PORELO_LIVE_HOLD_LOG` for holding the stream of projects for hours, as each test's comment says. The
  taken-branch test forwards the push, so it runs after the others. A change to how the plugin speaks to a daemon is
  handed over only after they ran.
- **The tests tagged `windows-ssh` run only in the *Windows* workflow, as `./gradlew windowsSshTest`**, once a
  night when main moved since its last green run, by hand, and for every release tag, whose Publish waits for it; a
  push to main and a pull request run none of them. They reach a stand-in daemon
  through Windows' own `ssh.exe` and an OpenSSH server on the same runner. That job runs on the Windows build of the
  GraalVM `porelo-machines` pins, as every other job runs on its Linux build.
