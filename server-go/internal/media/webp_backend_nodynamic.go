//go:build nodynamic

package media

// webpBuildTag records the compile-time selection of the WebP backend: the
// "nodynamic" build tag compiles out libwebp discovery entirely, so the
// transpiled pure-Go encoder is used regardless of installed libraries.
const webpBuildTag = "nodynamic"
