# Pal native plugins

Two independent Pal packages share this repository with the Android APK:

| Directory / plugin ID | Owns |
| --- | --- |
| `android_browser` | Device routing, observation, screenshots and explicit control capabilities |
| `android_companion` | Phone channel, pairing, slash command and device registration |

Both use the host Python interpreter and Pal's native plugin lifecycle. Neither
requires MCP, an Android SDK, an APK build or another checkout's plugin source.
The companion publishes the versioned device registry; the browser reads it on
each call. They retain separate activation and reload boundaries.

From this repository's root, with Pal installed:

```sh
pal package build pal_plugin/android_browser --output dist/plugins
pal package build pal_plugin/android_companion --output dist/plugins
```

The **Plugins** workflow builds both `.palpkg` artifacts and runs their tests
against its pinned Pal framework revision. Each artifact includes its own MIT
license. See the [browser guide](android_browser/README.md) for capabilities and
the [main guide](../README.md#使用) for companion pairing and channel setup.

Install the packages through Pal's package interface. Inspect installation and
activation results before requesting another reload. Existing plugin instances
reload independently; updating source alone does not update a running Pal.

To run the full host suite, install Pal's `test` extra, then run from this root:

```sh
python -m pytest -q tests/plugins tests/integration tests/acceptance
```

`pytest.ini` adds only this repository's two plugin source directories. Acceptance
tests create isolated runtimes and loopback peers; they do not operate a phone or
send messages to a live Pal.
