package com.danieldk.splatevpn.ui.theme

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

// Базовая тёмная палитра.
val BackgroundDark = Color(0xFF070B14)
val BackgroundDeep = Color(0xFF030509)
val SurfaceDark = Color(0xFF0F1626)
val SurfaceElevated = Color(0xFF151E33)

// Границы.
val BorderSubtle = Color(0xFF1E2B42)
val BorderMedium = Color(0xFF2A3B5A)
val GlassWhite = Color(0x0FFFFFFF)
val GlassBorder = Color(0x1FFFFFFF)

// Текст.
val TextPrimary = Color(0xFFF8FAFC)
val TextSecondary = Color(0xFF94A3B8)
val TextTertiary = Color(0xFF475569)

// Акценты.
val PrimaryBlue = Color(0xFF3B82F6)
val AccentCyan = Color(0xFF00F0FF)
val AccentTeal = Color(0xFF00E5FF)
val AccentEmerald = Color(0xFF10E79D)
val AccentAmber = Color(0xFFFFB300)
val AccentCrimson = Color(0xFFFF3366)
val AccentViolet = Color(0xFFA78BFA)

/**
 * Фоновые эффекты тем.
 */
enum class BackdropStyle {
    /** Лунный свет, заснеженные склоны и мягкий снегопад. */
    WINTER,
    /** Мягкие светящиеся сферы (базовая тёмная). */
    SOFT,

    /** Чёрный фон с мерцающими звёздами (AMOLED). */
    STARS,

    /** Фиолетовые стеклянные монолиты и мягкий контурный свет. */
    GRID,

    /** Плавные световые ленты (Северное сияние). */
    AURORA,

    /** Закатное солнце в стиле synthwave (Закат). */
    SUNSET,

    /** Расходящиеся концентрические кольца (OnePlus). */
    RINGS,

    /** Светлые пастельные облака (Светлая). */
    PASTEL,

    /** Подводные лучи, волны и воздушные пузырьки. */
    OCEAN,

    /** Ночной сад с ветвями и летящими лепестками. */
    SAKURA,
    /** Сумеречный зимний двор со снежным барсом и подвижной лапкой. */
    SNOW_LEOPARD,
    /** Новогодняя зимняя ночь: заснеженная набережная, нарядная ёлка, тёплые огни и снегопад. */
    NEW_YEAR,
    PONY,
    BLOOM
}

/** Ключи тем, сохраняемые в настройках. Порядок определяет порядок в сетке выбора. */
val ThemeKeys: List<String> = listOf(
    "dark", "amoled", "light", "system", "cyberpunk", "winter_auto", "winter", "winter_light", "new_year", "snow_leopard", "red", "aurora", "sunset", "ocean", "sakura", "pony", "winx"
)

/** Old backups and installations retain their selected replacement theme. */
fun canonicalThemeKey(key: String): String = when (val normalized = key.lowercase()) {
    "oneplus" -> "red"
    "christmas", "xmas" -> "new_year"
    else -> normalized
}

data class AppThemeColors(
    val background: Color,
    val backgroundDeep: Color,
    val surface: Color,
    val surfaceElevated: Color,
    val borderSubtle: Color,
    val borderMedium: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textTertiary: Color,
    /** Основной акцент темы (исторически назывался Cyan). */
    val accentCyan: Color,
    val accentEmerald: Color,
    val accentAmber: Color,
    val accentCrimson: Color,
    val accentViolet: Color,
    val accentBlue: Color,
    val glassSurface: Color,
    val glassSurfaceElevated: Color,
    val glassBorderLight: Color,
    val glassBorderDark: Color,
    val glassSpecular: Color,
    /** Цвет контента (текст/иконки) поверх заливки основного акцента. */
    val onAccent: Color,
    /** Второй цвет градиентов и выделений. */
    val accentSecondary: Color,
    /** Вторая и третья сферы анимированного фона. */
    val ambientB: Color,
    val ambientC: Color,
    /** Множитель яркости фоновых сфер. */
    val ambientIntensity: Float,
    val backdrop: BackdropStyle,
    val isDark: Boolean,
    /** Цвет активного защищенного туннеля (подключено). Адаптируется под визуальный стиль каждой темы. */
    val accentConnected: Color = accentCyan
)

/**
 * Вычисляет стеклянные поверхности из базовой палитры.
 */
private fun buildPalette(
    isDark: Boolean,
    background: Color,
    backgroundDeep: Color,
    surface: Color,
    surfaceElevated: Color,
    borderSubtle: Color,
    borderMedium: Color,
    textPrimary: Color,
    textSecondary: Color,
    textTertiary: Color,
    accent: Color,
    accentSecondary: Color,
    accentEmerald: Color,
    accentAmber: Color,
    accentCrimson: Color,
    accentViolet: Color,
    accentBlue: Color,
    onAccent: Color,
    ambientB: Color,
    ambientC: Color,
    ambientIntensity: Float,
    backdrop: BackdropStyle,
    glassAlpha: Float,
    glassBorderLight: Color,
    glassBorderDark: Color,
    glassSpecular: Color,
    accentConnected: Color = accent
): AppThemeColors = AppThemeColors(
    background = background,
    backgroundDeep = backgroundDeep,
    surface = surface,
    surfaceElevated = surfaceElevated,
    borderSubtle = borderSubtle,
    borderMedium = borderMedium,
    textPrimary = textPrimary,
    textSecondary = textSecondary,
    textTertiary = textTertiary,
    accentCyan = accent,
    accentEmerald = accentEmerald,
    accentAmber = accentAmber,
    accentCrimson = accentCrimson,
    accentViolet = accentViolet,
    accentBlue = accentBlue,
    glassSurface = surface.copy(alpha = glassAlpha),
    glassSurfaceElevated = surfaceElevated.copy(alpha = (glassAlpha + 0.08f).coerceAtMost(0.96f)),
    glassBorderLight = glassBorderLight,
    glassBorderDark = glassBorderDark,
    glassSpecular = glassSpecular,
    onAccent = onAccent,
    accentSecondary = accentSecondary,
    ambientB = ambientB,
    ambientC = ambientC,
    ambientIntensity = ambientIntensity,
    backdrop = backdrop,
    isDark = isDark,
    accentConnected = accentConnected
)

/** Тёмная: глубокий космический индиго, яркий циановый неон. */
val DarkThemeColors = buildPalette(
    isDark = true,
    background = Color(0xFF050914),
    backgroundDeep = Color(0xFF020408),
    surface = Color(0xFF0C1424),
    surfaceElevated = Color(0xFF141F38),
    borderSubtle = Color(0xFF1D2E4E),
    borderMedium = Color(0xFF2C436D),
    textPrimary = Color(0xFFF5F9FC),
    textSecondary = Color(0xFF96ACC8),
    textTertiary = Color(0xFF94A4BC),
    accent = Color(0xFF7BDDEC),
    accentSecondary = Color(0xFF829FFF),
    accentEmerald = Color(0xFF53DBAB),
    accentAmber = Color(0xFFF4C474),
    accentCrimson = Color(0xFFFF728A),
    accentViolet = Color(0xFFA488FA),
    accentBlue = Color(0xFF829FFF),
    onAccent = Color(0xFF001218),
    ambientB = Color(0xFF847CC7),
    ambientC = Color(0xFF2860EB),
    ambientIntensity = 0.88f,
    backdrop = BackdropStyle.SOFT,
    glassAlpha = 0.86f,
    glassBorderLight = Color(0x6EA0C5FF),
    glassBorderDark = Color(0x385580FF),
    glassSpecular = Color(0x44FFFFFF)
)

/** AMOLED: абсолютно чёрный фон, электрический неоново-аквамариновый акцент и глубокое звёздное небо. */
val AmoledThemeColors = buildPalette(
    isDark = true,
    background = Color(0xFF000000),
    backgroundDeep = Color(0xFF000000),
    surface = Color(0xFF060809),
    surfaceElevated = Color(0xFF0E1114),
    borderSubtle = Color(0xFF18202A),
    borderMedium = Color(0xFF253040),
    textPrimary = Color(0xFFF8FCFF),
    textSecondary = Color(0xFF8EA4BC),
    textTertiary = Color(0xFF879BA8),
    accent = Color(0xFF8EF0CF),
    accentSecondary = Color(0xFF67C9E0),
    accentEmerald = Color(0xFF00F5B0),
    accentAmber = Color(0xFFFFC942),
    accentCrimson = Color(0xFFFF3366),
    accentViolet = Color(0xFF8B9AFF),
    accentBlue = Color(0xFF00C8FF),
    onAccent = Color(0xFF001A16),
    ambientB = Color(0xFF0077B6),
    ambientC = Color(0xFF8EF0CF),
    ambientIntensity = 0.50f,
    backdrop = BackdropStyle.STARS,
    glassAlpha = 0.90f,
    glassBorderLight = Color(0x406CCFB8),
    glassBorderDark = Color(0x1AFFFFFF),
    glassSpecular = Color(0x28FFFFFF)
)

/** Светлая: чистая дневная палитра с контрастными карточками и мягким небесным фоном. */
val LightThemeColors = buildPalette(
    isDark = false,
    background = Color(0xFFF2F5FA),
    backgroundDeep = Color(0xFFE5ECF5),
    surface = Color(0xFFFFFFFF),
    surfaceElevated = Color(0xFFFFFFFF),
    borderSubtle = Color(0xFFD4DFEC),
    borderMedium = Color(0xFFA4B6CC),
    textPrimary = Color(0xFF0F172A),
    textSecondary = Color(0xFF475569),
    textTertiary = Color(0xFF64748B),
    accent = Color(0xFF1D63DC),
    accentSecondary = Color(0xFF635BFF),
    accentEmerald = Color(0xFF047857),
    accentAmber = Color(0xFFB45309),
    accentCrimson = Color(0xFFDC2646),
    accentViolet = Color(0xFF6D42C7),
    accentBlue = Color(0xFF1D63DC),
    onAccent = Color(0xFFFFFFFF),
    ambientB = Color(0xFFB6D3FA),
    ambientC = Color(0xFFD5C9FA),
    ambientIntensity = 0.34f,
    backdrop = BackdropStyle.PASTEL,
    glassAlpha = 0.94f,
    glassBorderLight = Color(0xEEFFFFFF),
    glassBorderDark = Color(0x3864748B),
    glassSpecular = Color(0xAAFFFFFF)
)

/** Cyberpunk: neon violet-cyan grid, moody synth city and light trails. */
val CyberpunkThemeColors = buildPalette(
    isDark = true,
    background = Color(0xFF120C22), backgroundDeep = Color(0xFF070510),
    surface = Color(0xFF21172F), surfaceElevated = Color(0xFF30233F),
    borderSubtle = Color(0xFF4D3B61), borderMedium = Color(0xFF80669B),
    textPrimary = Color(0xFFF7F1FF), textSecondary = Color(0xFFD5C5E8), textTertiary = Color(0xFFC5B5D8),
    accent = Color(0xFFD1ADFF), accentSecondary = Color(0xFF80E6DD),
    accentEmerald = Color(0xFF91DBBB), accentAmber = Color(0xFFF4D59B),
    accentCrimson = Color(0xFFFFA9CC), accentViolet = Color(0xFFCEB8FF), accentBlue = Color(0xFFACCEFF),
    onAccent = Color(0xFF21112F), ambientB = Color(0xFF7954A9), ambientC = Color(0xFF528E98),
    ambientIntensity = .42f, backdrop = BackdropStyle.GRID, glassAlpha = .88f,
    glassBorderLight = Color(0x708E74AC), glassBorderDark = Color(0x382B1C41), glassSpecular = Color(0x70EEE0FF)
)

val WinterThemeColors = buildPalette(
    isDark = true,
    background = Color(0xFF0B1829),
    backgroundDeep = Color(0xFF050E1B),
    surface = Color(0xFF14263B),
    surfaceElevated = Color(0xFF1C334B),
    borderSubtle = Color(0xFF30475F),
    borderMedium = Color(0xFF506B87),
    textPrimary = Color(0xFFF2F7FF),
    textSecondary = Color(0xFFBDD0E5),
    textTertiary = Color(0xFFADC2DA),
    accent = Color(0xFFADDFFF),
    accentSecondary = Color(0xFFD9D7FF),
    accentEmerald = Color(0xFF8DDCC5),
    accentAmber = Color(0xFFF4D29A),
    accentCrimson = Color(0xFFFFA6B4),
    accentViolet = Color(0xFFC8BDF5),
    accentBlue = Color(0xFFADDFFF),
    onAccent = Color(0xFF10263C),
    ambientB = Color(0xFF749CC8),
    ambientC = Color(0xFFBCCBEC),
    ambientIntensity = 0.55f,
    backdrop = BackdropStyle.WINTER,
    glassAlpha = 0.88f,
    glassBorderLight = Color(0x709BC7E8),
    glassBorderDark = Color(0x383D7195),
    glassSpecular = Color(0x70E5F4FF)
)

/** A separate daylight material and object atlas, with readable blue ink over pearl snow. */
val WinterLightThemeColors = buildPalette(
    isDark = false,
    background = Color(0xFFEFF5FC),
    backgroundDeep = Color(0xFFDFEAF6),
    surface = Color(0xFFFFFFFF),
    surfaceElevated = Color(0xFFF7FAFE),
    borderSubtle = Color(0xFFBFD0E3),
    borderMedium = Color(0xFF8AA6C2),
    textPrimary = Color(0xFF132A40),
    textSecondary = Color(0xFF334E68),
    textTertiary = Color(0xFF546E85),
    accent = Color(0xFF1D62A8),
    accentSecondary = Color(0xFF5A58A6),
    accentEmerald = Color(0xFF0A7560),
    accentAmber = Color(0xFF9A5B0B),
    accentCrimson = Color(0xFFBE2E56),
    accentViolet = Color(0xFF68519F),
    accentBlue = Color(0xFF1D62A8),
    onAccent = Color.White,
    ambientB = Color(0xFF9BC2E2),
    ambientC = Color(0xFFC4BFE4),
    ambientIntensity = .38f,
    backdrop = BackdropStyle.WINTER,
    glassAlpha = .94f,
    glassBorderLight = Color(0xEFFFFFFF),
    glassBorderDark = Color(0x487B9BBA),
    glassSpecular = Color(0xCFFFFFFF)
)

/** OnePlus: фирменный насыщенный красный на графитовом чёрном, расходящиеся кольца. */
val RedThemeColors = buildPalette(
    isDark = true,
    background = Color(0xFF080A0C),
    backgroundDeep = Color(0xFF030304),
    surface = Color(0xFF131518),
    surfaceElevated = Color(0xFF1B1E24),
    borderSubtle = Color(0xFF282E38),
    borderMedium = Color(0xFF3A424F),
    textPrimary = Color(0xFFF8F9FA),
    textSecondary = Color(0xFF9EA5B2),
    textTertiary = Color(0xFF9BA3AF),
    accent = Color(0xFFFF8C93),
    accentSecondary = Color(0xFFF1B1A0),
    accentEmerald = Color(0xFF67D8AA),
    accentAmber = Color(0xFFF0BF69),
    accentCrimson = Color(0xFFFF7890),
    accentViolet = Color(0xFFB0B5C2),
    accentBlue = Color(0xFFFF8C93),
    onAccent = Color(0xFF21070B),
    ambientB = Color(0xFFD5796E),
    ambientC = Color(0xFF920018),
    ambientIntensity = 0.82f,
    backdrop = BackdropStyle.RINGS,
    glassAlpha = 0.86f,
    glassBorderLight = Color(0x60F19CA3),
    glassBorderDark = Color(0x28FFFFFF),
    glassSpecular = Color(0x32FFFFFF)
)

/** Северное сияние: богатые изумрудно-бирюзово-фиолетовые ленты на глубокой арктической ночи. */
val AuroraThemeColors = buildPalette(
    isDark = true,
    background = Color(0xFF020E16),
    backgroundDeep = Color(0xFF01080E),
    surface = Color(0xFF06202C),
    surfaceElevated = Color(0xFF0B3040),
    borderSubtle = Color(0xFF135060),
    borderMedium = Color(0xFF1E7890),
    textPrimary = Color(0xFFE8FFF5),
    textSecondary = Color(0xFFA7C9C4),
    textTertiary = Color(0xFF87BAB3),
    accent = Color(0xFF83E4C2),
    accentSecondary = Color(0xFF85C9ED),
    accentEmerald = Color(0xFF00E676),
    accentAmber = Color(0xFFFFD04F),
    accentCrimson = Color(0xFFFF8198),
    accentViolet = Color(0xFFA78BFA),
    accentBlue = Color(0xFF85C9ED),
    onAccent = Color(0xFF001A10),
    ambientB = Color(0xFFA78BFA),
    ambientC = Color(0xFF85C9ED),
    ambientIntensity = 0.85f,
    backdrop = BackdropStyle.AURORA,
    glassAlpha = 0.84f,
    glassBorderLight = Color(0x6092DCC4),
    glassBorderDark = Color(0x3800C0FF),
    glassSpecular = Color(0x4420FFB0)
)

/** Закат: жаркие коралловые, золотые и глубокие пурпурные тона, ретро-солнце на горизонте. */
val SunsetThemeColors = buildPalette(
    isDark = true,
    background = Color(0xFF120414),
    backgroundDeep = Color(0xFF06010A),
    surface = Color(0xFF220E28),
    surfaceElevated = Color(0xFF301438),
    borderSubtle = Color(0xFF413044),
    borderMedium = Color(0xFF69506B),
    textPrimary = Color(0xFFFFF5ED),
    textSecondary = Color(0xFFDFC0B8),
    textTertiary = Color(0xFFB99BAA),
    accent = Color(0xFFFFAA87),
    accentSecondary = Color(0xFFF4CC89),
    accentEmerald = Color(0xFF25E8A0),
    accentAmber = Color(0xFFF4C474),
    accentCrimson = Color(0xFFFF7890),
    accentViolet = Color(0xFFC8A0ED),
    accentBlue = Color(0xFFFF8545),
    onAccent = Color(0xFF1C0804),
    ambientB = Color(0xFFF4CC89),
    ambientC = Color(0xFFA681B2),
    ambientIntensity = 0.85f,
    backdrop = BackdropStyle.SUNSET,
    glassAlpha = 0.88f,
    glassBorderLight = Color(0x68EAB2A2),
    glassBorderDark = Color(0x38BB6EFF),
    glassSpecular = Color(0x44FFDCC0)
)


val OceanThemeColors = buildPalette(
    isDark = true,
    background = Color(0xFF041721),
    backgroundDeep = Color(0xFF020C16),
    surface = Color(0xFF0B2230),
    surfaceElevated = Color(0xFF13303F),
    borderSubtle = Color(0xFF2D5361),
    borderMedium = Color(0xFF46717E),
    textPrimary = Color(0xFFEAF8FF),
    textSecondary = Color(0xFFB7D2D7),
    textTertiary = Color(0xFFA4C2CC),
    accent = Color(0xFF88DDC7),
    accentSecondary = Color(0xFF9ACCE8),
    accentEmerald = Color(0xFF62DEB4),
    accentAmber = Color(0xFFF4CB83),
    accentCrimson = Color(0xFFFF839C),
    accentViolet = Color(0xFFC1ABEE),
    accentBlue = Color(0xFF9BBFF9),
    onAccent = Color(0xFF031820),
    ambientB = Color(0xFF4E8DA0),
    ambientC = Color(0xFF64BBA7),
    ambientIntensity = .65f,
    backdrop = BackdropStyle.OCEAN,
    glassAlpha = 0.84f,
    glassBorderLight = Color(0x6082DCEC),
    glassBorderDark = Color(0x38376787),
    glassSpecular = Color(0x44D7F4FF)
)

val SakuraThemeColors = buildPalette(
    isDark = true,
    background = Color(0xFF140D1D),
    backgroundDeep = Color(0xFF090610),
    surface = Color(0xFF251A30),
    surfaceElevated = Color(0xFF30233D),
    borderSubtle = Color(0xFF493650),
    borderMedium = Color(0xFF6E536F),
    textPrimary = Color(0xFFFFF2F6),
    textSecondary = Color(0xFFE2CADB),
    textTertiary = Color(0xFFC4ADC8),
    accent = Color(0xFFF4B5CD),
    accentSecondary = Color(0xFFCCB8EF),
    accentEmerald = Color(0xFF83DDB5),
    accentAmber = Color(0xFFF0D19A),
    accentCrimson = Color(0xFFFF8FA9),
    accentViolet = Color(0xFFCCB8EF),
    accentBlue = Color(0xFFA8C5F2),
    onAccent = Color(0xFF250E1C),
    ambientB = Color(0xFFB18AC8),
    ambientC = Color(0xFFEC9BB9),
    ambientIntensity = 0.9f,
    backdrop = BackdropStyle.SAKURA,
    glassAlpha = 0.84f,
    glassBorderLight = Color(0x68F4B5CD),
    glassBorderDark = Color(0x386E536F),
    glassSpecular = Color(0x44FFF0F7)
)

/**
 * Разрешает ключ темы в палитру. Для "system" использует системный режим,
 * для неизвестных ключей — базовую тёмную тему.
 */
val PonyThemeColors = LightThemeColors.copy(
    background = Color(0xFFFAF6FE), backgroundDeep = Color(0xFFEFE7FA),
    surface = Color.White, surfaceElevated = Color(0xFFFCF8FF),
    borderSubtle = Color(0xFFD9C7E9), borderMedium = Color(0xFFB296CA),
    textPrimary = Color(0xFF2B1C3A), textSecondary = Color(0xFF524063), textTertiary = Color(0xFF6E5C80),
    accentCyan = Color(0xFF7842AC), accentConnected = Color(0xFF7842AC),
    accentSecondary = Color(0xFFA82F75), accentViolet = Color(0xFF7842AC), accentBlue = Color(0xFF2865B0),
    ambientB = Color(0xFFE6A8D4), ambientC = Color(0xFFA2DCF2), ambientIntensity = .42f,
    glassSurface = Color(0xF6FFFFFF), glassSurfaceElevated = Color(0xF8FCF8FF),
    glassBorderLight = Color(0xEEFFFFFF), glassBorderDark = Color(0x45B296CA),
    backdrop = BackdropStyle.PONY
)

val WinxThemeColors = LightThemeColors.copy(
    background = Color(0xFFFCF5F9), backgroundDeep = Color(0xFFF6E7F1),
    surface = Color.White, surfaceElevated = Color(0xFFFFF8FC),
    borderSubtle = Color(0xFFE5C4D8), borderMedium = Color(0xFFC896B4),
    textPrimary = Color(0xFF381C2F), textSecondary = Color(0xFF624255), textTertiary = Color(0xFF7D5D70),
    accentCyan = Color(0xFFAA296F), accentConnected = Color(0xFFAA296F),
    accentSecondary = Color(0xFF276A99), accentViolet = Color(0xFF8142AE), accentBlue = Color(0xFF276A99),
    ambientB = Color(0xFFEFB6D1), ambientC = Color(0xFFA3DDF0), ambientIntensity = .42f,
    glassSurface = Color(0xF6FFFFFF), glassSurfaceElevated = Color(0xF8FFF8FC),
    glassBorderLight = Color(0xEEFFFFFF), glassBorderDark = Color(0x45C896B4),
    backdrop = BackdropStyle.BLOOM
)

val SnowLeopardThemeColors = buildPalette(
    isDark = true,
    background = Color(0xFF0C1520),
    backgroundDeep = Color(0xFF060B12),
    surface = Color(0xFF13202F),
    surfaceElevated = Color(0xFF1B2C40),
    borderSubtle = Color(0xFF263B52),
    borderMedium = Color(0xFF395572),
    textPrimary = Color(0xFFF1F7FC),
    textSecondary = Color(0xFFBBD0E4),
    textTertiary = Color(0xFF9AB4CC),
    accent = Color(0xFF7DD3FC),
    accentSecondary = Color(0xFFBAE6FD),
    accentEmerald = Color(0xFF34D399),
    accentAmber = Color(0xFFFBBF24),
    accentCrimson = Color(0xFFFB7185),
    accentViolet = Color(0xFFA5B4FC),
    accentBlue = Color(0xFF60A5FA),
    onAccent = Color(0xFF06131F),
    ambientB = Color(0xFF38BDF8),
    ambientC = Color(0xFF94A3B8),
    ambientIntensity = 0.55f,
    backdrop = BackdropStyle.SNOW_LEOPARD,
    glassAlpha = 0.78f,
    glassBorderLight = Color(0x62BAE6FD),
    glassBorderDark = Color(0x3C334E68),
    glassSpecular = Color(0x3EE0F2FE),
    accentConnected = Color(0xFF7DD3FC)
)

/** Новый год: полуночная хвойно-синяя зима, тёплое шампанское золото огней и рубиновые акценты. */
val NewYearThemeColors = buildPalette(
    isDark = true,
    background = Color(0xFF07131A),
    backgroundDeep = Color(0xFF030A0F),
    surface = Color(0xFF0E1D25),
    surfaceElevated = Color(0xFF162933),
    borderSubtle = Color(0xFF263E4A),
    borderMedium = Color(0xFF3F5E6D),
    textPrimary = Color(0xFFFFFAF0),
    textSecondary = Color(0xFFD2D8DC),
    textTertiary = Color(0xFFABB8C0),
    accent = Color(0xFFFFD17A),
    accentSecondary = Color(0xFFFF7A88),
    accentEmerald = Color(0xFF66DFAB),
    accentAmber = Color(0xFFFFC55C),
    accentCrimson = Color(0xFFFF7A88),
    accentViolet = Color(0xFFCBB8FF),
    accentBlue = Color(0xFF8FD3FF),
    onAccent = Color(0xFF221402),
    ambientB = Color(0xFFD94A5E),
    ambientC = Color(0xFF2C9C8A),
    ambientIntensity = 0.70f,
    backdrop = BackdropStyle.NEW_YEAR,
    glassAlpha = 0.80f,
    glassBorderLight = Color(0x6EFFE1A8),
    glassBorderDark = Color(0x3E2A4A58),
    glassSpecular = Color(0x52FFF4DC),
    accentConnected = Color(0xFFFFD17A)
)

fun resolveThemeColors(themeKey: String, isSystemDark: Boolean): AppThemeColors =
    when (canonicalThemeKey(themeKey)) {
        "amoled" -> AmoledThemeColors
        "light" -> LightThemeColors
        "cyberpunk" -> CyberpunkThemeColors
        "winter_auto" -> if (isSystemDark) WinterThemeColors else WinterLightThemeColors
        "winter" -> WinterThemeColors
        "winter_light" -> WinterLightThemeColors
        "new_year" -> NewYearThemeColors
        "snow_leopard" -> SnowLeopardThemeColors
        "red" -> RedThemeColors
        "aurora" -> AuroraThemeColors
        "sunset" -> SunsetThemeColors
        "ocean" -> OceanThemeColors
        "sakura" -> SakuraThemeColors
        "pony" -> PonyThemeColors
        "winx" -> WinxThemeColors
        "system" -> if (isSystemDark) DarkThemeColors else LightThemeColors
        else -> DarkThemeColors
    }

fun getProtocolColor(protocol: String, colors: AppThemeColors = DarkThemeColors): Color {
    if (!colors.isDark) return when (protocol.lowercase()) {
        "vless" -> colors.accentViolet
        "vmess", "tuic" -> colors.accentBlue
        "trojan", "wireguard", "wg", "amneziawg" -> colors.accentEmerald
        "warp" -> colors.accentAmber
        "anytls" -> colors.accentCyan
        "shadowsocks", "ss" -> colors.accentAmber
        "hysteria", "hysteria2", "hy2" -> colors.accentCrimson
        else -> colors.accentCyan
    }
    val raw = when (protocol.lowercase()) {
        "vless" -> lerpColor(Color(0xFFA78BFA), colors.accentViolet, 0.55f)
        "vmess" -> lerpColor(Color(0xFF00E5FF), colors.accentCyan, 0.50f)
        "trojan" -> lerpColor(Color(0xFF10E79D), colors.accentEmerald, 0.55f)
        "shadowsocks", "ss" -> lerpColor(Color(0xFFFFB300), colors.accentAmber, 0.55f)
        "hysteria", "hysteria2", "hy2" -> lerpColor(Color(0xFFFF4D79), colors.accentCrimson, 0.55f)
        "warp" -> lerpColor(Color(0xFFF59E0B), colors.accentAmber, 0.45f)
        "wireguard", "wg", "amneziawg" -> lerpColor(Color(0xFF34D399), colors.accentEmerald, 0.50f)
        "tuic" -> lerpColor(Color(0xFF38BDF8), colors.accentBlue, 0.55f)
        "anytls" -> lerpColor(Color(0xFF22D3EE), colors.accentSecondary, 0.50f)
        else -> colors.accentCyan
    }
    return ensureMinContrast(raw, colors.surfaceElevated, 4.5f)
}

private fun lerpColor(a: Color, b: Color, t: Float): Color {
    val k = t.coerceIn(0f, 1f)
    return Color(
        red = a.red + (b.red - a.red) * k,
        green = a.green + (b.green - a.green) * k,
        blue = a.blue + (b.blue - a.blue) * k,
        alpha = a.alpha + (b.alpha - a.alpha) * k
    )
}

private fun ensureMinContrast(foreground: Color, background: Color, minRatio: Float): Color {
    val bgLum = background.luminance()
    fun ratio(fg: Color): Float {
        val fgLum = fg.luminance()
        return (maxOf(fgLum, bgLum) + 0.05f) / (minOf(fgLum, bgLum) + 0.05f)
    }
    if (ratio(foreground) >= minRatio) return foreground
    val target = if (bgLum < 0.5f) Color.White else Color(0xFF071018)
    var lo = 0f
    var hi = 1f
    repeat(10) {
        val mid = (lo + hi) * 0.5f
        if (ratio(lerpColor(foreground, target, mid)) >= minRatio) hi = mid else lo = mid
    }
    return lerpColor(foreground, target, hi)
}

val LocalAppThemeColors = compositionLocalOf { DarkThemeColors }

/** Filled controls choose their own foreground; secondary/error fills can differ from primary. */
internal fun contentColorOn(fill: Color): Color {
    val dark = Color(0xFF071018)
    val lightness = fill.luminance()
    if ((lightness + 0.05f) / (dark.luminance() + 0.05f) >= 4.5f) return dark
    return if (1.05f / (lightness + 0.05f) >= 4.5f) Color.White else Color.Black
}
