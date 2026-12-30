package cn.nynu.campusdemo.feature.power

// Called by the flow's synchronized members or while handling its current reply.

internal fun PowerNativeFlow.openSelectionLocked(): PowerActionResult {
    val current = state
    if (current.selection != null) return PowerActionResult.OK
    if (!current.authorization.authorized) {
        return PowerActionResult.rejected(PowerRejection.NotAuthorized, PowerNativeCopy.NOT_AUTHORIZED)
    }
    if (pending != null || current.readingBusy) {
        return PowerActionResult.rejected(PowerRejection.Busy, PowerNativeCopy.BUSY)
    }
    update(current.copy(selection = PowerSelectionState(step = PowerSelectionStep.Areas), issue = null))
    return PowerActionResult.OK
}

internal fun PowerNativeFlow.selectAreaLocked(areaId: String): PowerActionResult {
    val current = state
    val selection = current.selection
        ?: return PowerActionResult.rejected(PowerRejection.NoSelection, PowerNativeCopy.NO_SELECTION)
    if (!current.authorization.authorized) {
        return PowerActionResult.rejected(PowerRejection.NotAuthorized, PowerNativeCopy.NOT_AUTHORIZED)
    }
    if (pending != null || current.readingBusy) {
        return PowerActionResult.rejected(PowerRejection.Busy, PowerNativeCopy.BUSY)
    }
    selection.step as? PowerSelectionStep.Areas
        ?: return PowerActionResult.rejected(PowerRejection.NotAvailable, PowerNativeCopy.AREA_NOT_SELECTED)
    val area = areas().firstOrNull { it.id == areaId }
        ?: return PowerActionResult.rejected(PowerRejection.InvalidSelection, PowerNativeCopy.BAD_SELECTION)
    update(current.copy(selection = selection.copy(step = PowerSelectionStep.Buildings(area), issue = null)))
    return PowerActionResult.OK
}

internal fun PowerNativeFlow.selectBuildingLocked(buildingId: String): PowerActionResult {
    val current = state
    val selection = current.selection
        ?: return PowerActionResult.rejected(PowerRejection.NoSelection, PowerNativeCopy.NO_SELECTION)
    if (!current.authorization.authorized) {
        return PowerActionResult.rejected(PowerRejection.NotAuthorized, PowerNativeCopy.NOT_AUTHORIZED)
    }
    if (pending != null || current.readingBusy) {
        return PowerActionResult.rejected(PowerRejection.Busy, PowerNativeCopy.BUSY)
    }
    val step = selection.step as? PowerSelectionStep.Buildings
        ?: return PowerActionResult.rejected(PowerRejection.NotAvailable, PowerNativeCopy.BUILDING_NOT_SELECTED)
    val building = buildings(step.area).firstOrNull { it.id == buildingId }
        ?: return PowerActionResult.rejected(PowerRejection.InvalidSelection, PowerNativeCopy.BAD_SELECTION)
    val bundled = runCatching { directory?.bundledGroups(building) }.getOrNull()?.takeIf { it.isNotEmpty() }
    if (bundled != null) {
        val floors = bundled.map { PowerFloorChoice(it.floor, it.rooms) }
        update(
            current.copy(
                selection = selection.copy(
                    step = PowerSelectionStep.Floors(building, floors, PowerFloorOrigin.Bundled),
                    issue = null,
                ),
            ),
        )
        return PowerActionResult.OK
    }
    val static = runCatching { directory?.staticFloors(building) }.getOrNull()?.takeIf { it.isNotEmpty() }
    if (static != null) {
        val floors = static.map { PowerFloorChoice(it, emptyList()) }
        update(
            current.copy(
                selection = selection.copy(
                    step = PowerSelectionStep.Floors(building, floors, PowerFloorOrigin.Static),
                    issue = null,
                ),
            ),
        )
        return PowerActionResult.OK
    }
    return startRoomsReadLocked(
        building = building,
        floor = null,
        origin = PowerFloorOrigin.Official,
        back = PowerSelectionStep.Buildings(step.area),
    )
}

internal fun PowerNativeFlow.selectFloorLocked(floor: DormFloor): PowerActionResult {
    val current = state
    val selection = current.selection
        ?: return PowerActionResult.rejected(PowerRejection.NoSelection, PowerNativeCopy.NO_SELECTION)
    if (!current.authorization.authorized) {
        return PowerActionResult.rejected(PowerRejection.NotAuthorized, PowerNativeCopy.NOT_AUTHORIZED)
    }
    if (pending != null || current.readingBusy) {
        return PowerActionResult.rejected(PowerRejection.Busy, PowerNativeCopy.BUSY)
    }
    val step = selection.step as? PowerSelectionStep.Floors
        ?: return PowerActionResult.rejected(PowerRejection.NotAvailable, PowerNativeCopy.FLOOR_NOT_SELECTED)
    val choice = step.floors.firstOrNull { it.floor == floor }
        ?: return PowerActionResult.rejected(PowerRejection.InvalidSelection, PowerNativeCopy.BAD_SELECTION)
    if (step.origin == PowerFloorOrigin.Static) {
        return startRoomsReadLocked(step.building, choice.floor, PowerFloorOrigin.Static, back = step)
    }
    if (choice.rooms.isEmpty()) {
        return PowerActionResult.rejected(PowerRejection.InvalidSelection, PowerNativeCopy.BAD_SELECTION)
    }
    update(
        current.copy(
            selection = selection.copy(
                step = PowerSelectionStep.Rooms(
                    building = step.building,
                    floor = choice.floor,
                    rooms = choice.rooms,
                    origin = step.origin,
                    floors = step.floors,
                ),
                issue = null,
            ),
        ),
    )
    return PowerActionResult.OK
}

internal fun PowerNativeFlow.retryRoomsReadLocked(): PowerActionResult {
    val current = state
    val selection = current.selection
        ?: return PowerActionResult.rejected(PowerRejection.NoSelection, PowerNativeCopy.NO_SELECTION)
    if (!current.authorization.authorized) {
        return PowerActionResult.rejected(PowerRejection.NotAuthorized, PowerNativeCopy.NOT_AUTHORIZED)
    }
    if (pending != null || current.readingBusy) {
        return PowerActionResult.rejected(PowerRejection.Busy, PowerNativeCopy.BUSY)
    }
    val step = selection.step as? PowerSelectionStep.RoomReadFailed
        ?: return PowerActionResult.rejected(PowerRejection.NotAvailable, PowerNativeCopy.NO_ROOM_RETRY)
    return startRoomsReadLocked(step.building, step.floor, step.origin, step.back)
}

internal fun PowerNativeFlow.chooseRoomLocked(roomId: String): PowerActionResult {
    val current = state
    val selection = current.selection
        ?: return PowerActionResult.rejected(PowerRejection.NoSelection, PowerNativeCopy.NO_SELECTION)
    if (!current.authorization.authorized) {
        return PowerActionResult.rejected(PowerRejection.NotAuthorized, PowerNativeCopy.NOT_AUTHORIZED)
    }
    if (confirming || pending != null || current.readingBusy) {
        return PowerActionResult.rejected(PowerRejection.Busy, PowerNativeCopy.BUSY)
    }
    val step = selection.step as? PowerSelectionStep.Rooms
        ?: return PowerActionResult.rejected(PowerRejection.NotAvailable, PowerNativeCopy.ROOMS_NOT_SELECTED)
    val room = step.rooms.firstOrNull { it.id == roomId }
        ?: return PowerActionResult.rejected(PowerRejection.InvalidSelection, PowerNativeCopy.BAD_SELECTION)
    val binding = dormBinding(step.building, room, clock())
        ?: return PowerActionResult.rejected(PowerRejection.InvalidSelection, PowerNativeCopy.ROOM_INVALID)
    val atGeneration = generation
    confirming = true
    val saved = try {
        attempt { bindings.save(binding) }
    } finally {
        confirming = false
    }
    if (!saved) {
        val latest = state
        if (latest.selection != null) {
            update(latest.copy(selection = latest.selection.copy(issue = PowerNativeCopy.SAVE_FAILED)))
        }
        return PowerActionResult.rejected(PowerRejection.SaveFailed, PowerNativeCopy.SAVE_FAILED)
    }
    // 保存期间页面被 reset（账号/代次变化）时不采用旧选择；迟到状态不会复活旧页面。
    if (generation != atGeneration) {
        return PowerActionResult.rejected(PowerRejection.NotAvailable, "页面状态已变化，请重新选择")
    }
    bindingLoaded = true
    val snapshot = runCatching { readings.snapshot(binding) }.getOrNull()
    val latest = state
    update(
        latest.copy(
            binding = binding,
            roomLabel = binding.displayLabel().ifEmpty { null },
            ledger = snapshot?.ledger?.takeIf { it.last != null || it.points.isNotEmpty() },
            selection = null,
            issue = null,
        ),
    )
    refreshLocked()
    return PowerActionResult.OK
}

internal fun PowerNativeFlow.closeSelectionLocked(): PowerActionResult {
    val current = state
    if (current.selection == null) {
        return PowerActionResult.rejected(PowerRejection.NotAvailable, PowerNativeCopy.NO_SELECTION)
    }
    if (pending is PowerNativeFlow.Pending.RoomsRead) cancelPending()
    update(current.copy(selection = null))
    return PowerActionResult.OK
}

internal fun PowerNativeFlow.selectionBackLocked(): PowerActionResult {
    val current = state
    val selection = current.selection
        ?: return PowerActionResult.rejected(PowerRejection.NotAvailable, PowerNativeCopy.NO_SELECTION)
    when (val step = selection.step) {
        PowerSelectionStep.Areas -> update(current.copy(selection = null))
        is PowerSelectionStep.Buildings -> update(
            current.copy(selection = selection.copy(step = PowerSelectionStep.Areas, issue = null)),
        )
        is PowerSelectionStep.Floors -> update(
            current.copy(selection = selection.copy(step = PowerSelectionStep.Buildings(step.building.area), issue = null)),
        )
        is PowerSelectionStep.Rooms -> update(
            current.copy(
                selection = selection.copy(
                    step = PowerSelectionStep.Floors(step.building, step.floors, step.origin),
                    issue = null,
                ),
            ),
        )
        is PowerSelectionStep.LoadingRooms -> {
            if (pending is PowerNativeFlow.Pending.RoomsRead) cancelPending()
            update(current.copy(selection = selection.copy(step = step.back, issue = null)))
        }
        is PowerSelectionStep.RoomReadFailed -> update(
            current.copy(selection = selection.copy(step = step.back, issue = null)),
        )
    }
    return PowerActionResult.OK
}

private fun PowerNativeFlow.startRoomsReadLocked(
    building: DormBuilding,
    floor: DormFloor?,
    origin: PowerFloorOrigin,
    back: PowerSelectionStep,
): PowerActionResult {
    val current = state
    val selection = current.selection
        ?: return PowerActionResult.rejected(PowerRejection.NoSelection, PowerNativeCopy.NO_SELECTION)
    val request = PowerReadRequest.rooms(building)
    if (request == null) {
        val failed = PowerSelectionStep.RoomReadFailed(
            building, floor, origin, back, PowerNativeCopy.roomsFailure("upstream", floor != null),
        )
        update(current.copy(selection = selection.copy(step = failed, issue = null)))
        return PowerActionResult.rejected(PowerRejection.InvalidSelection, PowerNativeCopy.ROOM_INVALID)
    }
    val ticket = nextTicket()
    val operation = PowerNativeFlow.Pending.RoomsRead(ticket, building, floor, origin, back)
    pending = operation
    update(
        current.copy(
            selection = selection.copy(
                step = PowerSelectionStep.LoadingRooms(building, floor, origin, back),
                issue = null,
            ),
        ),
    )
    val started = attempt { gateway.read(ticket, request) { reply -> onReply(ticket, reply) } }
    if (!started && pending === operation) {
        pending = null
        val failed = PowerSelectionStep.RoomReadFailed(building, floor, origin, back, PowerNativeCopy.ROOMS_REFUSED)
        update(state.copy(selection = state.selection?.copy(step = failed, issue = null)))
    }
    return PowerActionResult.OK
}

internal fun PowerNativeFlow.completeRoomsRead(operation: PowerNativeFlow.Pending.RoomsRead, reply: PowerReadReply) {
    val selection = state.selection
    if (selection == null) {
        update(state)
        return
    }
    when (val outcome = PowerOfficialReply.read(PowerReadKind.Rooms, reply)) {
        is PowerReadOutcome.Accepted -> {
            val next: PowerSelectionStep? = if (operation.floor != null) {
                val group = PowerOfficialRooms.fromFloor(operation.building, operation.floor, outcome.data)
                if (group == null) null else {
                    val floors = (operation.back as? PowerSelectionStep.Floors)?.floors.orEmpty()
                    PowerSelectionStep.Rooms(
                        building = operation.building,
                        floor = operation.floor,
                        rooms = group.rooms,
                        origin = operation.origin,
                        floors = floors,
                    )
                }
            } else {
                PowerOfficialRooms.fromBuilding(operation.building, outcome.data)?.let { floors ->
                    PowerSelectionStep.Floors(operation.building, floors, PowerFloorOrigin.Official)
                }
            }
            if (next != null) {
                update(state.copy(selection = selection.copy(step = next, issue = null)))
            } else {
                val failed = PowerSelectionStep.RoomReadFailed(
                    operation.building, operation.floor, operation.origin, operation.back,
                    PowerNativeCopy.roomsFailure("upstream", operation.floor != null),
                )
                update(state.copy(selection = selection.copy(step = failed, issue = null)))
            }
        }
        is PowerReadOutcome.Failed -> {
            if (outcome.authRequired) {
                update(
                    state.copy(
                        selection = null,
                        authorization = PowerAuthorization.LoginRequired(outcome.message),
                    ),
                )
            } else {
                val failed = PowerSelectionStep.RoomReadFailed(
                    operation.building, operation.floor, operation.origin, operation.back,
                    PowerNativeCopy.roomsFailure(outcome.code, operation.floor != null),
                )
                update(state.copy(selection = selection.copy(step = failed, issue = null)))
            }
        }
    }
}
