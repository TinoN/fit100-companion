package app.fit100companion.ui.sport

import androidx.annotation.StringRes
import androidx.compose.ui.graphics.Color
import app.fit100companion.R
import app.fit100companion.model.SportKind

/** Families of sports that share an image palette and backdrop. */
enum class SportFamily(val start: Color, val end: Color, val backdrop: Backdrop) {
    RUN(Color(0xFFD9482B), Color(0xFFF2A541), Backdrop.HILLS),
    WALK(Color(0xFF2F7A47), Color(0xFF93C25B), Backdrop.HILLS),
    HIKE(Color(0xFF2A5E48), Color(0xFF7FA86F), Backdrop.MOUNTAINS),
    BIKE(Color(0xFF1C4C86), Color(0xFF3D94CC), Backdrop.HILLS),
    WATER(Color(0xFF0A6F75), Color(0xFF45BFC9), Backdrop.WAVES),
    INDOOR(Color(0xFF8A3B2A), Color(0xFFD9784A), Backdrop.ROOM),
    GYM(Color(0xFF4E3A8E), Color(0xFF8E6CD3), Backdrop.ROOM),
    MIND(Color(0xFF7A4767), Color(0xFFC995B6), Backdrop.ROOM),
    ENERGY(Color(0xFFB0164F), Color(0xFFEE6A8F), Backdrop.ROOM),
    OTHER(Color(0xFF4D646F), Color(0xFF8FA6B1), Backdrop.ROOM),
}

/** What is drawn behind the pictogram. */
enum class Backdrop { HILLS, MOUNTAINS, WAVES, ROOM }

val SportKind.family: SportFamily
    get() = when (this) {
        SportKind.OUTDOOR_RUNNING -> SportFamily.RUN
        SportKind.TREADMILL, SportKind.INDOOR_WALKING -> SportFamily.INDOOR
        SportKind.OUTDOOR_WALKING -> SportFamily.WALK
        SportKind.HIKING -> SportFamily.HIKE
        SportKind.POOL_SWIMMING -> SportFamily.WATER
        SportKind.OUTDOOR_CYCLING -> SportFamily.BIKE
        SportKind.INDOOR_CYCLING, SportKind.ROWING_MACHINE, SportKind.ELLIPTICAL -> SportFamily.INDOOR
        SportKind.FITNESS, SportKind.STRENGTH_TRAINING, SportKind.CROSS_TRAINING -> SportFamily.GYM
        SportKind.YOGA, SportKind.PILATES, SportKind.MEDITATION -> SportFamily.MIND
        SportKind.DANCE, SportKind.HIIT -> SportFamily.ENERGY
        SportKind.UNKNOWN -> SportFamily.OTHER
    }

/** The sport's name, e.g. "Outdoor run". */
@get:StringRes
val SportKind.labelRes: Int
    get() = when (this) {
        SportKind.OUTDOOR_RUNNING -> R.string.sport_outdoor_running
        SportKind.TREADMILL -> R.string.sport_treadmill
        SportKind.OUTDOOR_WALKING -> R.string.sport_outdoor_walking
        SportKind.INDOOR_WALKING -> R.string.sport_indoor_walking
        SportKind.HIKING -> R.string.sport_hiking
        SportKind.POOL_SWIMMING -> R.string.sport_pool_swimming
        SportKind.OUTDOOR_CYCLING -> R.string.sport_outdoor_cycling
        SportKind.INDOOR_CYCLING -> R.string.sport_indoor_cycling
        SportKind.FITNESS -> R.string.sport_fitness
        SportKind.ROWING_MACHINE -> R.string.sport_rowing_machine
        SportKind.STRENGTH_TRAINING -> R.string.sport_strength_training
        SportKind.YOGA -> R.string.sport_yoga
        SportKind.PILATES -> R.string.sport_pilates
        SportKind.DANCE -> R.string.sport_dance
        SportKind.ELLIPTICAL -> R.string.sport_elliptical
        SportKind.CROSS_TRAINING -> R.string.sport_cross_training
        SportKind.HIIT -> R.string.sport_hiit
        SportKind.MEDITATION -> R.string.sport_meditation
        SportKind.UNKNOWN -> R.string.sport_unknown
    }
