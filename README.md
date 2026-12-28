# ViaProxyBeta2Release
[ViaProxy](https://github.com/RaphiMC/ViaProxy) plugin which implements the [Beta2Release](https://github.com/DirtPowered/Beta2Release) proxy.

**This plugin requires at least Java 21**

## Installation and Usage

For the experimental fixture archive, see [installation instructions in Russian](docs/INSTALL-RU.md).
The fixture is not an official release and is suitable only for isolated testing.

1. Download the latest version from [GitHub Actions](https://github.com/ViaVersionAddons/ViaProxyBeta2Release/actions/workflows/build.yml).
2. Put the jar file into the plugins folder of ViaProxy
3. Run ViaProxy. You should now be able to connect with a beta 1.7.3 client to ViaProxy (same port).

## Chat for legacy clients
Russian letters in server chat messages are transliterated to Latin characters before
being displayed to legacy clients (for example, `Привет, чай!` becomes
`Privet, chay!`). Titles and action bars that Beta2Release renders as chat are
also transliterated. Formatting codes and outgoing messages are not changed by
this feature, which does not by itself add support for other client versions.
The Gradle `check` task also verifies the chat and title mixin redirects against
the configured Beta2Release dependency; this is not a substitute for testing
the packaged plugin in ViaProxy.

Partial chunk updates are split into the sections actually present instead of
replacing missing sections with air. This applies to both Beta and experimental
Alpha clients; partial updates still need live-server coverage.

Experimental protocol work for Alpha protocols 13/14 and 1–6 (1.0.15–1.2.6) is described in
[docs/alpha-1.2.6.md](docs/alpha-1.2.6.md). The incomplete prototype is enabled
by default but is not yet verified with a real client. A limited synthetic-client
test against a real vanilla server has passed. Disable the experiment with
`-Db2r.experimentalAlpha=false` before `-jar`.

## Testing
Run `./gradlew check` when the configured dependencies are available. The Alpha
documentation also describes optional loopback-only ViaProxy smoke tests using
synthetic clients, with either a protocol peer or a supplied vanilla 1.20.4
server; they do not replace real-client gameplay or authentication testing.

## Contact
If you encounter any issues, please report them on the
[issue tracker](https://github.com/ViaVersionAddons/ViaProxyBeta2Release/issues).  
If you just want to talk or need help using ViaProxyBeta2Release feel free to join my
[Discord](https://raphimc.net/discord).
