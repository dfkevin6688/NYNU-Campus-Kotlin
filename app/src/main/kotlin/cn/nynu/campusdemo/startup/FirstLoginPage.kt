package cn.nynu.campusdemo

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.nynu.campusdemo.feature.timetable.CampusRecovery
import cn.nynu.campusdemo.feature.timetable.CampusState
import cn.nynu.campusdemo.feature.timetable.LoginState
import cn.nynu.campusdemo.feature.home.Scene
import cn.nynu.campusdemo.designsystem.SceneArtImage
import cn.nynu.campusdemo.core.model.validOwner

@Composable
internal fun FirstLoginPage(
    state: CampusState, dark: Boolean, hint: String, rememberDefault: Boolean,
    accounts: (() -> Unit)?, cats: () -> Unit, retry: () -> Unit,
    login: (String, String, Boolean) -> Unit
) {
    val palette = MaterialTheme.colorScheme
    val sky = if (dark) palette.background else Color(0xff97d0ff)
    val sheet = if (dark) Color(0xff11263b) else Color(0xfff6faff)
    val busy = state.busy
    val ready = state.login == LoginState.SignedOut || state.login == LoginState.Expired
    val entrance = remember { Animatable(0f) }
    LaunchedEffect(ready) {
        if (ready) entrance.animateTo(1f, tween(420, easing = LinearOutSlowInEasing))
    }
    Column(Modifier.fillMaxSize().background(sheet).imePadding().verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth().background(Brush.verticalGradient(
            0f to sky, .65f to sky, 1f to sheet)), contentAlignment = Alignment.TopCenter) {
            BoxWithConstraints(Modifier.widthIn(max = 560.dp).fillMaxWidth().clipToBounds()) {
                val artHeight = maxWidth * .80f
                val zoom by animateFloatAsState(if (busy && ready) 1.08f else 1f,
                    tween(850), label = "走近校门")
                SceneArtImage(Scene.Gate, dark,
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(artHeight)
                        .graphicsLayer {
                            scaleX = zoom
                            scaleY = zoom
                            transformOrigin = TransformOrigin(.56f, .6f)
                        }, contentScale = ContentScale.Crop, contentDescription = null)
                Box(Modifier.matchParentSize().background(Brush.verticalGradient(
                    0f to sky, .2f to sky.copy(alpha = 0f), .84f to sheet.copy(alpha = 0f), 1f to sheet)))
                Column(Modifier.statusBarsPadding().padding(start = 26.dp, end = 22.dp, top = 15.dp)
                    .padding(bottom = artHeight * .58f)) {
                    Text("南师一览", color = palette.onSurface, fontSize = 35.sp, lineHeight = 44.sp,
                        letterSpacing = 1.sp, fontWeight = FontWeight.ExtraBold)
                    Text("南阳师范学院", color = if (dark) palette.primary else Color(0xff255678),
                        fontSize = 15.sp, letterSpacing = 2.sp)
                }
                if (ready && busy) LoginFlight(Modifier.align(Alignment.BottomCenter)
                    .fillMaxWidth().height(artHeight))
            }
        }
        Column(Modifier.widthIn(max = 480.dp).fillMaxWidth().navigationBarsPadding()
            .padding(horizontal = 24.dp).padding(bottom = 16.dp)
            .graphicsLayer { translationY = (1f - entrance.value) * 18.dp.toPx() }) {
            if (!ready) {
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(state.progress.ifBlank { state.message.ifBlank { "正在读取校园账号" } },
                    Modifier.padding(vertical = 12.dp), color = if (busy) palette.primary else palette.error)
                if (state.recoveryAction != CampusRecovery.None) {
                    TextButton(retry) { Text(state.recoveryButtonLabel) }
                }
                return@Column
            }
            Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("校园登录", Modifier.weight(1f), color = palette.onSurface,
                    fontSize = 24.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold)
                if (accounts != null) TextButton(accounts, enabled = !busy) { Text("账号管理") }
            }
            Spacer(Modifier.height(8.dp))
            CampusCredentials(hint, rememberDefault, state, dark, login)
            Spacer(Modifier.height(10.dp))
            TextButton(cats, Modifier.align(Alignment.CenterHorizontally).heightIn(min = 48.dp),
                enabled = !busy) {
                Mark(Glyph.cats, 19.dp)
                Spacer(Modifier.width(7.dp))
                Text("先逛逛南师咪咪")
                Spacer(Modifier.width(4.dp))
                Mark(Glyph.arrow, 15.dp)
            }
        }
    }
}

private const val LoginLock = "M5 10H19Q21 10 21 12V19Q21 21 19 21H5Q3 21 3 19V12Q3 10 5 10ZM7 10V7A5 5 0 0 1 17 7V10M12 14V17"
private const val LoginEye = "M2 12Q12 -3 22 12Q12 27 2 12ZM9 12A3 3 0 1 0 15 12A3 3 0 1 0 9 12"

@Composable
private fun CampusCredentials(hint: String, rememberDefault: Boolean, state: CampusState,
                              dark: Boolean, login: (String, String, Boolean) -> Unit) {
    val palette = MaterialTheme.colorScheme
    val busy = state.busy
    var id by remember(hint) { mutableStateOf(hint) }
    var secret by remember(hint) { mutableStateOf("") }
    var visible by remember(hint) { mutableStateOf(false) }
    var keep by rememberSaveable(rememberDefault) { mutableStateOf(rememberDefault) }
    val focus = LocalFocusManager.current
    val valid = validOwner(id) && secret.isNotEmpty() && !busy
    val submit = {
        if (valid) {
            focus.clearFocus()
            visible = false
            login(id, secret, keep)
            secret = ""
        }
    }
    val ink = if (dark) Color(0xffacc7e0) else Color(0xff486782)
    val onBlue = if (dark) Color(0xff083257) else Color.White
    val fill = if (dark) palette.surface else Color(0xffe6f0fc)
    val colors = TextFieldDefaults.colors(
        focusedContainerColor = fill, unfocusedContainerColor = fill, disabledContainerColor = fill,
        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
        disabledIndicatorColor = Color.Transparent, unfocusedLabelColor = ink, disabledLabelColor = ink,
        focusedLabelColor = palette.primary, cursorColor = palette.primary)
    val shape = RoundedCornerShape(18.dp)
    val field = Modifier.fillMaxWidth().heightIn(min = 60.dp)
    TextField(id, { if (it.length <= 40) id = it.trim() }, field,
        enabled = !busy, singleLine = true, label = { Text("学号") },
        leadingIcon = { Mark(Glyph.user, 22.dp, palette.primary) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Next),
        colors = colors, shape = shape)
    Spacer(Modifier.height(14.dp))
    TextField(secret, { if (it.length <= 256) secret = it }, field,
        enabled = !busy, singleLine = true, label = { Text("统一认证密码") },
        leadingIcon = { Mark(LoginLock, 21.dp, palette.primary) },
        trailingIcon = {
            IconButton({ visible = !visible }, Modifier.semantics {
                contentDescription = if (visible) "隐藏密码" else "显示密码"
            }, enabled = !busy) {
                Mark(if (visible) LoginEye else LoginEye + "M3 3L21 21", 21.dp, ink)
            }
        },
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { submit() }), colors = colors, shape = shape)
    Row(Modifier.fillMaxWidth().heightIn(min = 58.dp)
        .toggleable(keep, enabled = !busy, role = Role.Checkbox) { keep = it },
        verticalAlignment = Alignment.CenterVertically) {
        Checkbox(keep, null, enabled = !busy, colors = CheckboxDefaults.colors(uncheckedColor = ink, checkmarkColor = onBlue))
        Spacer(Modifier.width(9.dp))
        Text("在本机加密记住密码", fontSize = 14.sp, color = ink)
    }
    val error = when {
        busy -> ""
        id.isNotEmpty() && !validOwner(id) && secret.isNotEmpty() -> "请检查学号格式"
        else -> state.message
    }
    if (error.isNotBlank()) {
        Text(error, Modifier.padding(bottom = 12.dp).semantics { liveRegion = LiveRegionMode.Polite },
            color = palette.error, style = MaterialTheme.typography.bodyMedium)
    }
    Button(submit, Modifier.fillMaxWidth().heightIn(min = 56.dp).semantics {
        liveRegion = LiveRegionMode.Polite
    }, enabled = valid, shape = shape, colors = ButtonDefaults.buttonColors(
        contentColor = onBlue,
        disabledContainerColor = if (busy) palette.primary else if (dark) Color(0xff244663) else Color(0xffcfe5fc),
        disabledContentColor = if (busy) onBlue else if (dark) palette.primary else Color(0xff345f86))) {
        if (busy) {
            CircularProgressIndicator(Modifier.size(19.dp), color = LocalContentColor.current, strokeWidth = 2.dp)
            Spacer(Modifier.width(10.dp))
        }
        Text(if (busy) state.progress else "登录并同步课表", fontSize = 16.sp, fontWeight = FontWeight.Bold)
    }
}

// The plane is decorative. The button reports actual gateway progress independently.
@Composable
private fun LoginFlight(modifier: Modifier) {
    val flight = remember { Animatable(0f) }
    LaunchedEffect(Unit) { flight.animateTo(1f, tween(1850, easing = LinearEasing)) }
    Canvas(modifier) {
        val t = flight.value
        if (t >= 1f) return@Canvas
        fun point(f: Float) = Offset(size.width * (-.08f + 1.18f * f),
            size.height * (.43f - .13f * f - .13f * f * f + .035f * kotlin.math.sin(6f * f)))
        val trail = Path()
        for (i in 0..32) {
            val p = point(t - (32 - i) * .009f)
            if (i == 0) trail.moveTo(p.x, p.y) else trail.lineTo(p.x, p.y)
        }
        drawPath(trail, Color.White.copy(alpha = .88f), style = Stroke(2.dp.toPx(),
            cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 6.dp.toPx()))))
        val p = point(t)
        translate(p.x, p.y) {
            rotate((point(t + .01f) - p).let { Math.toDegrees(kotlin.math.atan2(it.y, it.x).toDouble()).toFloat() },
                Offset.Zero) {
                scale(1.dp.toPx(), Offset.Zero) {
                    drawPath(Path().apply { moveTo(-15f,-12f); lineTo(19f,0f); lineTo(-15f,12f)
                        lineTo(-9f,0f); close() }, Color.White)
                    drawPath(Path().apply { moveTo(-9f,0f); lineTo(19f,0f); lineTo(-15f,12f); close() },
                        Color(0xff4196e4))
                    drawLine(Color(0xff1c6aab), Offset(-9f,0f), Offset(19f,0f), 1.2f)
                }
            }
        }
    }
}
