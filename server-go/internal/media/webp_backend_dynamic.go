//go:build !nodynamic

package media

// webpBuildTag records the compile-time selection of the WebP backend. It is
// deliberately independent from CGO_ENABLED: CGO_ENABLED=1 only changes ELF
// linkage, while the gen2brain/webp package decides at runtime whether the
// system libwebp can actually be loaded (webp.Dynamic()).
const webpBuildTag = "dynamic-enabled"
