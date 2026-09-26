package quoi.module.impl.floor7

internal object AutoP5ArrowAim {
    fun dropCorrection(distance: Double): Double {
        var travelled = 0.0
        var speed = 3.0
        var verticalSpeed = 0.0
        var drop = 0.0
        repeat(160) {
            travelled += speed
            speed *= 0.99
            drop += verticalSpeed
            verticalSpeed = (verticalSpeed - 0.05) * 0.99
            if (travelled >= distance) return -drop
        }
        return -drop
    }
}
