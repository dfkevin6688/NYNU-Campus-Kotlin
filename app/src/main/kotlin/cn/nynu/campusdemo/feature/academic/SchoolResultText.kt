package cn.nynu.campusdemo.feature.academic

// Match the existing ECMAScript text readers, including BOM, excluding NEL.
internal fun ecmaSchoolWhitespace(it: Char): Boolean =
    it in '\u0009'..'\u000D' || it == ' ' || it == '\u00A0' || it == '\u1680' ||
        it in '\u2000'..'\u200A' || it == '\u2028' || it == '\u2029' || it == '\u202F' ||
        it == '\u205F' || it == '\u3000' || it == '\uFEFF'
