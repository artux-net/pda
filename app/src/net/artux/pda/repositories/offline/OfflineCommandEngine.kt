package net.artux.pda.repositories.offline

import com.google.gson.Gson
import net.artux.pdanetwork.model.ArmorDto
import net.artux.pdanetwork.model.ArtifactDto
import net.artux.pdanetwork.model.DetectorDto
import net.artux.pdanetwork.model.GangRelationDto
import net.artux.pdanetwork.model.ItemsContainer
import net.artux.pdanetwork.model.ItemDto
import net.artux.pdanetwork.model.MedicineDto
import net.artux.pdanetwork.model.ParameterDto
import net.artux.pdanetwork.model.StoryData
import net.artux.pdanetwork.model.StoryDto
import net.artux.pdanetwork.model.StoryStateDto
import net.artux.pdanetwork.model.WeaponDto
import timber.log.Timber
import java.util.UUID

/**
 * Offline interpreter for the server commands, mirroring the backend's
 * ActionService semantics: money/xp add with a floor of zero, countable items
 * merge by baseId, non-countable wearables auto-equip, the state command
 * advances the story state and recursively applies the new stage's
 * server-side actions from the bundled story.
 */
class OfflineCommandEngine(
    private val story: StoryDto?,
    private val catalog: ItemsContainer?,
    private val gson: Gson
) {

    /**
     * Mirrors the backend ActionService.operateActions: one command key at a
     * time. "timer:"-prefixed params are scheduled server-side online - the
     * prologue uses none, so they are skipped with a warning here.
     */
    fun operateActions(actions: Map<String, List<String>>?, state: StoryData) {
        operateActions(actions, state, 0)
    }

    private fun operateActions(actions: Map<String, List<String>>?, state: StoryData, depth: Int) {
        if (actions.isNullOrEmpty() || depth >= MAX_COMMAND_DEPTH) return
        if (depth == MAX_COMMAND_DEPTH - 1) {
            Timber.w("Offline command recursion limit reached")
            return
        }
        for ((command, params) in actions) {
            try {
                val timerParam = params.firstOrNull { it.lowercase().contains("timer:") }
                if (timerParam != null) {
                    Timber.w("Offline mode ignores scheduled command '$command' ($timerParam)")
                    continue
                }
                doCommand(command, params, state, depth)
            } catch (e: Exception) {
                Timber.e(e, "Offline error executing command $command")
            }
        }
    }

    private fun doCommand(command: String, params: List<String>, state: StoryData, depth: Int) {
        when (command) {
            "add", "+" -> for (value in params) {
                val param = value.split(":")
                if (param[0].isNumeric()) {
                    addItem(state, param[0].toInt(), param[1].toInt())
                } else if (param[0].contains("relation") && param.size >= 2) {
                    addRelation(state, gangById(param[0].substringAfter("relation_").toInt()), param[1].toInt())
                } else if (param.size == 2) {
                    addValue(state, param[0], param[1].toInt())
                } else {
                    addKey(state, value)
                }
            }

            "remove", "-" -> for (pass in params) {
                val values = pass.split(":")
                if (values[0].contains("relation") && values.size >= 2) {
                    addRelation(state, gangById(values[0].substringAfter("relation_").toInt()), -values[1].toInt())
                } else if (values.size == 2 && values[0].isNumeric()) {
                    deleteItem(state, values[0].toInt(), values[1].toInt())
                } else if (values.size == 2) {
                    addValue(state, values[0], -values[1].toInt())
                } else {
                    state.parameters.removeIf { it.key == pass }
                }
            }

            "=", "setValue" -> for (pass in params) {
                val values = pass.split(":")
                setValue(state, values[0], values[1].toInt())
            }

            "*", "multiply" -> for (pass in params) {
                val values = pass.split(":")
                multiplyValue(state, values[0], values[1].toInt())
            }

            "setMoney", "money" -> for (pass in params) {
                state.money = (state.money + pass.toInt()).coerceAtLeast(0)
            }

            "setItem", "item" -> for (pass in params) {
                val key = pass.split(":")
                if (key.size == 2 && key[0].isNumeric()) {
                    addItem(state, key[0].toInt(), key[1].toInt())
                } else if (key.size == 2) {
                    setQuantity(state, UUID.fromString(key[0]), key[1].toInt())
                } else {
                    Timber.w("Offline unsupported item command value: $pass")
                }
            }

            "item_condition", "setItemCondition", "itemCondition" -> {
                val conditions = HashMap<UUID, Float>()
                for (pass in params) {
                    val key = pass.split(":")
                    conditions[UUID.fromString(key[0])] = key[1].toFloat()
                }
                for (item in state.armors) if (conditions.containsKey(item.id)) item.condition = conditions[item.id]
                for (item in state.weapons) if (conditions.containsKey(item.id)) item.condition = conditions[item.id]
            }

            "xp", "setXp" -> for (pass in params) {
                state.xp = (state.xp + pass.toInt()).coerceAtLeast(0)
            }

            "set", "setMainItem" -> for (pass in params) {
                setWearableItem(state, pass)
            }

            "note" -> Timber.i("Offline mode drops note: ${params.joinToString()}")
            "achieve" -> Timber.i("Offline mode drops achievement: $params")

            "relation", "setRelation" -> {
                val gang: String
                val relation: String
                when (params.size) {
                    2 -> {
                        gang = params[0]
                        relation = params[1]
                    }

                    1 -> {
                        val values = params[0].split(":")
                        gang = values[0]
                        relation = values[1]
                    }

                    else -> return
                }
                setRelation(state, GangName.valueOf(gang), relation.toInt())
            }

            "group", "setGroup" -> {
                state.gang = if (params[0].isNumeric())
                    StoryData.GangEnum.valueOf(gangById(params[0].toInt()).name)
                else
                    StoryData.GangEnum.valueOf(params[0])
            }

            "reset" -> if (params.isEmpty()) {
                resetAll(state)
            } else for (pass in params) {
                when {
                    pass.matches("-?\\d+".toRegex()) -> state.storyStates
                        .firstOrNull { it.storyId == pass.toInt() }
                        ?.let {
                            it.chapterId = 1
                            it.stageId = 0
                            it.setOver(false)
                        }

                    pass.contains("relation") -> addRelation(
                        state,
                        gangById(pass.substringAfter("relation_").toInt()),
                        0
                    )

                    pass.contains("wearable") -> {
                        for (item in state.weapons) item.setEquipped(false)
                        for (item in state.armors) item.setEquipped(false)
                        for (item in state.detectors) item.setEquipped(false)
                    }

                    pass.contains("weapons") -> for (item in state.weapons) item.setEquipped(false)
                    pass.contains("armors") -> for (item in state.armors) item.setEquipped(false)

                    pass.contains("items") -> resetItems(state)
                }
            }

            "exitStory" -> state.currentState()?.setCurrent(false)
            "finishStory" -> state.currentState()?.let {
                it.setOver(true)
                it.setCurrent(false)
            }

            "state" -> {
                if (params.isEmpty()) return
                val storyId = params[0].split(":")[0].toInt()
                var storyState = state.storyStates.firstOrNull { it.storyId == storyId }
                if (storyState == null) {
                    storyState = StoryStateDto()
                    storyState.storyId = storyId
                    storyState.setCurrent(true)
                    state.storyStates.add(storyState)
                } else {
                    storyState.setCurrent(true)
                }
                for (entry in params) {
                    val values = entry.split(":")
                    if (values.size < 3) continue
                    val chapter = values[1].toInt()
                    val stage = values[2].toInt()
                    storyState.chapterId = chapter
                    storyState.stageId = stage
                    // The server applies the new stage's server-side actions itself;
                    // client-only commands (playMusic, openStage...) are not server
                    // commands and are ignored here, exactly like backend-side.
                    val stageActions = story
                        ?.chapters?.get(chapter.toString())
                        ?.stages?.get(stage.toString())
                        ?.actions
                    if (stageActions != null)
                        operateActions(stageActions, state, depth + 1)
                }
            }

            else -> Timber.w("Offline unsupported command: $command = $params")
        }
    }

    private fun setWearableItem(state: StoryData, pass: String) {
        val uuid: UUID? = if (pass.isNumeric()) {
            val baseId = pass.toInt()
            var found: UUID? = null
            for (item in state.weapons) if (item.baseId == baseId) found = item.id
            if (found == null) for (item in state.armors) if (item.baseId == baseId) found = item.id
            if (found == null) for (item in state.detectors) if (item.baseId == baseId) found = item.id
            found
        } else {
            UUID.fromString(pass)
        }
        if (uuid == null) return
        toggleEquipped(state.weapons, uuid)
        toggleEquipped(state.armors, uuid)
        toggleEquipped(state.detectors, uuid)
    }

    private fun toggleEquipped(wearables: List<*>, uuid: UUID) {
        for (wearable in wearables) when (wearable) {
            is WeaponDto -> if (wearable.id == uuid) wearable.setEquipped(wearable.isEquipped()?.not() ?: true)
            is ArmorDto -> if (wearable.id == uuid) wearable.setEquipped(wearable.isEquipped()?.not() ?: true)
            is DetectorDto -> if (wearable.id == uuid) wearable.setEquipped(wearable.isEquipped()?.not() ?: true)
        }
    }

    private fun setQuantity(state: StoryData, id: UUID, quantity: Int) {
        for (item in state.weapons) if (item.id == id) { item.quantity = quantity; return }
        for (item in state.armors) if (item.id == id) { item.quantity = quantity; return }
        for (item in state.medicines) if (item.id == id) { item.quantity = quantity; return }
        for (item in state.detectors) if (item.id == id) { item.quantity = quantity; return }
        for (item in state.artifacts) if (item.id == id) { item.quantity = quantity; return }
        for (item in state.bullets) if (item.id == id) { item.quantity = quantity; return }
        for (item in state.items) if (item.id == id) item.quantity = quantity
    }

    private fun resetAll(state: StoryData) {
        state.money = INITIAL_MONEY
        resetRelations(state)
        state.parameters.clear()
        resetItems(state)
    }

    private fun resetItems(state: StoryData) {
        state.armors.clear()
        state.bullets.clear()
        state.weapons.clear()
        state.medicines.clear()
        state.artifacts.clear()
        state.detectors.clear()
        state.items.clear()
    }

    private fun resetRelations(state: StoryData) {
        for (gang in GangName.values()) setRelation(state, gang, 0)
    }

    private fun addValue(state: StoryData, key: String, value: Int) {
        val existing = state.parameters.firstOrNull { it.key == key }
        if (existing != null)
            existing.value = existing.value + value
        else
            state.parameters.add(ParameterDto().key(key).value(value))
    }

    private fun addKey(state: StoryData, key: String) {
        if (state.parameters.none { it.key == key })
            state.parameters.add(ParameterDto().key(key).value(1))
    }

    private fun setValue(state: StoryData, key: String, value: Int) {
        val existing = state.parameters.firstOrNull { it.key == key }
        if (existing != null)
            existing.value = value
        else
            state.parameters.add(ParameterDto().key(key).value(value))
    }

    private fun multiplyValue(state: StoryData, key: String, multiplier: Int) {
        val existing = state.parameters.firstOrNull { it.key == key }
        if (existing != null)
            existing.value = existing.value * multiplier
        else
            state.parameters.add(ParameterDto().key(key).value(multiplier))
    }

    private fun addRelation(state: StoryData, gang: GangName, value: Int) {
        val relations = state.relations ?: GangRelationDto().also { state.relations = it }
        when (gang) {
            GangName.LONERS -> relations.loners = (relations.loners ?: 0) + value
            GangName.BANDITS -> relations.bandits = (relations.bandits ?: 0) + value
            GangName.MILITARY -> relations.military = (relations.military ?: 0) + value
            GangName.LIBERTY -> relations.liberty = (relations.liberty ?: 0) + value
            GangName.DUTY -> relations.duty = (relations.duty ?: 0) + value
            GangName.MONOLITH -> relations.monolith = (relations.monolith ?: 0) + value
            GangName.MERCENARIES -> relations.mercenaries = (relations.mercenaries ?: 0) + value
            GangName.SCIENTISTS -> relations.scientists = (relations.scientists ?: 0) + value
            GangName.CLEAR_SKY -> relations.clearSky = (relations.clearSky ?: 0) + value
        }
    }

    private fun setRelation(state: StoryData, gang: GangName, value: Int) {
        val relations = state.relations ?: GangRelationDto().also { state.relations = it }
        when (gang) {
            GangName.LONERS -> relations.loners = value
            GangName.BANDITS -> relations.bandits = value
            GangName.MILITARY -> relations.military = value
            GangName.LIBERTY -> relations.liberty = value
            GangName.DUTY -> relations.duty = value
            GangName.MONOLITH -> relations.monolith = value
            GangName.MERCENARIES -> relations.mercenaries = value
            GangName.SCIENTISTS -> relations.scientists = value
            GangName.CLEAR_SKY -> relations.clearSky = value
        }
    }

    private fun gangById(id: Int): GangName =
        GangName.values().firstOrNull { it.numericId == id } ?: GangName.LONERS

    /**
     * Mirrors the backend ItemService.addItem: countable types merge into the
     * existing stack by baseId, non-countable wearables auto-equip when nothing
     * of that type is equipped yet.
     */
    private fun addItem(state: StoryData, baseId: Int, quantity: Int) {
        val items = catalog ?: return
        val source = findCatalogItem(items, baseId) ?: run {
            Timber.w("Offline catalog has no item with baseId $baseId")
            return
        }
        val id = UUID.randomUUID()
        when (source) {
            is WeaponDto -> {
                val existing = state.weapons.firstOrNull { it.baseId == baseId }
                if (existing != null) return // weapons never stack; first one wins
                state.weapons.add(
                    gson.fromJson(gson.toJson(source), WeaponDto::class.java).apply {
                        this.id = id
                        this.quantity = quantity
                        setEquipped(state.weapons.none { it.isEquipped() == true })
                    }
                )
            }

            is ArmorDto -> {
                val existing = state.armors.firstOrNull { it.baseId == baseId }
                if (existing != null) return
                state.armors.add(
                    gson.fromJson(gson.toJson(source), ArmorDto::class.java).apply {
                        this.id = id
                        this.quantity = quantity
                        setEquipped(state.armors.none { it.isEquipped() == true })
                    }
                )
            }

            is DetectorDto -> {
                val existing = state.detectors.firstOrNull { it.baseId == baseId }
                if (existing != null) return
                state.detectors.add(
                    gson.fromJson(gson.toJson(source), DetectorDto::class.java).apply {
                        this.id = id
                        this.quantity = quantity
                        setEquipped(state.detectors.none { it.isEquipped() == true })
                    }
                )
            }

            is MedicineDto -> {
                val existing = state.medicines.firstOrNull { it.baseId == baseId }
                if (existing != null) {
                    existing.quantity += quantity
                } else {
                    state.medicines.add(
                        gson.fromJson(gson.toJson(source), MedicineDto::class.java).apply {
                            this.id = id
                            this.quantity = quantity
                        }
                    )
                }
            }

            is ArtifactDto -> {
                val existing = state.artifacts.firstOrNull { it.baseId == baseId }
                if (existing != null) {
                    existing.quantity += quantity
                } else {
                    state.artifacts.add(
                        gson.fromJson(gson.toJson(source), ArtifactDto::class.java).apply {
                            this.id = id
                            this.quantity = quantity
                        }
                    )
                }
            }

            is ItemDto -> {
                if (source.type == ItemDto.TypeEnum.BULLET) {
                    val existing = state.bullets.firstOrNull { it.baseId == baseId }
                    if (existing != null) {
                        existing.quantity += quantity
                    } else {
                        state.bullets.add(
                            gson.fromJson(gson.toJson(source), ItemDto::class.java).apply {
                                this.id = id
                                this.quantity = quantity
                            }
                        )
                    }
                } else {
                    val existing = state.items.firstOrNull { it.baseId == baseId }
                    if (existing != null) {
                        existing.quantity += quantity
                    } else {
                        state.items.add(
                            gson.fromJson(gson.toJson(source), ItemDto::class.java).apply {
                                this.id = id
                                this.quantity = quantity
                            }
                        )
                    }
                }
            }
        }
    }

    private fun findCatalogItem(catalog: ItemsContainer, baseId: Int): Any? {
        for (item in catalog.weapons.orEmpty()) if (item.baseId == baseId) return item
        for (item in catalog.armors.orEmpty()) if (item.baseId == baseId) return item
        for (item in catalog.medicines.orEmpty()) if (item.baseId == baseId) return item
        for (item in catalog.detectors.orEmpty()) if (item.baseId == baseId) return item
        for (item in catalog.artifacts.orEmpty()) if (item.baseId == baseId) return item
        for (item in catalog.bullets.orEmpty()) if (item.baseId == baseId) return item
        for (item in catalog.usual.orEmpty()) if (item.baseId == baseId) return item
        return null
    }

    private fun deleteItem(state: StoryData, baseId: Int, quantity: Int) {
        var left = quantity
        fun <T> removeFrom(list: MutableList<T>, id: (T) -> UUID?, qty: (T) -> Int, setQty: (T, Int) -> Unit) {
            val iterator = list.iterator()
            while (iterator.hasNext() && left > 0) {
                val item = iterator.next()
                val remaining = qty(item) - left
                if (remaining > 0) {
                    setQty(item, remaining)
                    left = 0
                } else {
                    left = -remaining
                    iterator.remove()
                }
            }
        }

        removeFrom(state.bullets, { it.id }, { it.quantity }, { i, q -> i.quantity = q })
        removeFrom(state.medicines, { it.id }, { it.quantity }, { i, q -> i.quantity = q })
        removeFrom(state.artifacts, { it.id }, { it.quantity }, { i, q -> i.quantity = q })
        removeFrom(state.items, { it.id }, { it.quantity }, { i, q -> i.quantity = q })
        removeFrom(state.weapons, { it.id }, { it.quantity }, { i, q -> i.quantity = q })
        removeFrom(state.armors, { it.id }, { it.quantity }, { i, q -> i.quantity = q })
        removeFrom(state.detectors, { it.id }, { it.quantity }, { i, q -> i.quantity = q })
    }

    private fun StoryData.currentState(): StoryStateDto? =
        storyStates.firstOrNull { it.isCurrent == true }

    private fun String.isNumeric(): Boolean = matches("[0-9]+".toRegex())

    private enum class GangName(val numericId: Int) {
        LONERS(0), BANDITS(1), MILITARY(2), LIBERTY(3), DUTY(4),
        MONOLITH(5), MERCENARIES(6), SCIENTISTS(7), CLEAR_SKY(8)
    }

    companion object {
        private const val INITIAL_MONEY = 500
        private const val MAX_COMMAND_DEPTH = 16
    }
}
