package quoi.api.events

import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.decoration.ArmorStand
import quoi.api.colour.Colour
import quoi.api.events.core.CancellableEvent
import quoi.api.events.core.Event

abstract class EntityEvent {
    class Attack(val entity: Entity) : CancellableEvent()
    class Pick(val entity: Entity) : CancellableEvent()
    class Spawn(val entity: Entity) : Event()
    class Despawn(val entity: Entity) : Event()

    /** Start of ClientLevel.removeEntity, with why it goes (LegitRoutes' boom-term); upstream's [Despawn] has no reason. */
    class Remove(val entity: Entity, val reason: Entity.RemovalReason) : CancellableEvent()
    class ArmorStandHeadEquipmentUpdate(val entity: ArmorStand) : Event()
    class ForceGlow(val entity: Entity) : CancellableEvent() {
        var overlayColour: Colour? = null
        var overlayDepth: Boolean = false
        var isGlowing: Boolean = false
        var glowColour: Colour = Colour.WHITE
            set(value) {
                isGlowing = true
                field = value
            }
    }
}
