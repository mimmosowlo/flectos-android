# Wrapper provenance

The Windows launcher was regenerated with the project's pinned Gradle 8.14.5
distribution (distribution SHA-256 remains in gradle-wrapper.properties).
The official source is https://github.com/gradle/gradle/tree/v8.14.5.

The existing, CI-pinned gradle-wrapper.jar is unchanged:
`cb0da6751c2b753a16ac168bb354870ebb1e162e9083f116729cec9c781156b8`.
Its manifest does not declare Main-Class. The generated Windows script therefore
uses the same classpath and org.gradle.wrapper.GradleWrapperMain entry point as
the existing POSIX launcher, instead of the generated script's -jar invocation.
Only those two invocation lines differ from the generated template.

The windows-wrapper CI job exercises the actual Windows command processor,
including a checkout path containing spaces. No Android signing credentials are
needed for this check.
