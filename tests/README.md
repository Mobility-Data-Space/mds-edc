# End-to-end tests

`./gradlew test` runs only the fast tests. The slow ones are run by tag:

```shell
./gradlew slowTests -Ptags=daps        # DAPS suites, embedded runtimes
./gradlew slowTests -Ptags=dcp         # DCP suites, embedded runtimes
./gradlew slowTests -Ptags=docker      # DAPS and DCP suites against the Docker images, and the images' boot
./gradlew slowTests -Ptags=tck         # DSP and DCP TCK
./gradlew slowTests -Ptags=vanilla-edc # interoperability with a vanilla EDC control plane
```

## Runtimes

The connectors and the wallet run in one of two ways (`RuntimeType`):

- `EMBEDDED` (default): in the test JVM. Quick to start, and you can debug it.
- `DOCKER`: as the launcher's Docker image, built from `launchers/Dockerfile`. This catches what the embedded runtime
  misses, like a dependency missing from a distribution or a setting that only works in the test JVM.

A test class gets the type from its annotations: `@DockerTest` declares `@RunsOn(RuntimeType.DOCKER)`. To run a suite in
both ways, its setup goes in an abstract class extended by one subclass per runtime type:

```java
abstract class DapsSetup extends Tests { /* extensions and participants */ }

@DapsTest
@Nested
class Daps extends DapsSetup { }

@DockerTest
@Nested
class DapsDocker extends DapsSetup { }
```

`DapsDocker` must not extend `Daps`: JUnit tags are inherited, so it would also be run by `-Ptags=daps`.

`slowTests` builds the launcher distributions the images are made from. When running a Docker test from the IDE, build
them first with `./gradlew :launchers:<launcher>:distTar`.

The containers use the host network, so the configuration (localhost endpoints and ports) is the same as for the
embedded runtime. Host networking is supported only on Linux, so on other platforms use the embedded runtime.

Some tests reach into the runtime, so they need it embedded:
- the in-memory launcher tests, whose vault can't be seeded from outside the runtime
- `PoliciesTest`, which calls the policy engine directly
- `DcpTckTest`, which writes straight into the wallet's credential request store

## Vanilla EDC

`VanillaControlPlane` runs the upstream control plane image (`ghcr.io/eclipse-edc/controlplane`, pinned in
`src/test/resources/vanilla-edc/Dockerfile`) with no MDS extension, configured only through its settings and its
Management API v5, as another participant of the dataspace would do. It is a virtual control plane hosting a single
participant context, that uses DCP with the MDS wallet and issuer. The `vanilla-edc` tests verify that an MDS connector
interoperates with it, each of them as consumer and as provider.

The shared scenarios (the `Tests` of a suite) use the connectors through `Connector`, implemented by `MdsConnector`
(Management API v4) and `VanillaConnector` (Management API v5), so they run with any of them as provider and consumer.
The vanilla setup of a suite is a `@ParameterizedClass` over both directions, so that a single environment serves them:
the static extensions of a setup cannot be booted twice in the same run.

The image has no data plane: an `MdsDataPlane` (the `data-plane-standalone` launcher) is registered on it through the
Management API v5, and runs its side of the transfers over the Data Plane Signaling API. A `MdsDataPlane` works with
any `SignalingControlPlane`, an MDS connector or a vanilla control plane.
