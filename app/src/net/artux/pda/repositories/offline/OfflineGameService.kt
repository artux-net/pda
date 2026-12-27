package net.artux.pda.repositories.offline

import com.google.gson.Gson
import net.artux.pda.repositories.Cache
import net.artux.pdanetwork.model.CommandBlock
import net.artux.pdanetwork.model.GangRelationDto
import net.artux.pdanetwork.model.SellerDto
import net.artux.pdanetwork.model.StoryData
import net.artux.pdanetwork.model.StoryDto
import net.artux.pdanetwork.model.StoryInfo
import net.artux.pdanetwork.model.StoryStateDto
import net.artux.pdanetwork.model.UserDto
import org.threeten.bp.OffsetDateTime
import timber.log.Timber
import java.util.Random
import java.util.UUID
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

/**
 * Local replacement for the pdanetwork backend while playing as an unregistered
 * guest: serves story content and the item catalog from the bundled assets and
 * interprets the server commands locally, so the prologue runs with zero
 * network. Guest progress persists in its own cache, never touching the
 * logged-in player's.
 */
@Singleton
class OfflineGameService @Inject constructor(
    private val gson: Gson,
    private val content: OfflineContent,
    @Named("offline") private val stateStore: Cache<StoryData>
) {

    private val state: StoryData by lazy {
        stateStore.get(STORE_KEY) ?: seedState().also { stateStore.put(STORE_KEY, it) }
    }

    private val engine: OfflineCommandEngine by lazy {
        OfflineCommandEngine(content.story(), content.itemsContainer, gson)
    }

    private val guestId = UUID.randomUUID()

    private fun persist() = stateStore.put(STORE_KEY, state)

    fun getMember(): Result<UserDto> = runCatching {
        UserDto().apply {
            id = guestId
            login = GUEST_LOGIN
            email = "$GUEST_LOGIN@offline.pda"
            name = ""
            nickname = "Сталкер-одиночка"
            avatar = "0"
            pdaId = state.pdaId.toLong()
            role = UserDto.RoleEnum.USER
            gang = UserDto.GangEnum.LONERS
            xp = state.xp
            registration = OffsetDateTime.now()
            lastLoginAt = OffsetDateTime.now()
        }
    }

    fun stories(): Result<List<StoryInfo>> = runCatching {
        listOfNotNull(content.storyInfo())
    }

    fun getStory(storyId: Int): Result<StoryDto> {
        val story = content.story()
        return if (story != null && story.id.toInt() == storyId)
            Result.success(story)
        else
            Result.failure(Exception("Сюжет недоступен в офлайн-режиме"))
    }

    fun getItems(): Result<net.artux.pdanetwork.model.ItemsContainer> {
        val items = content.itemsContainer
        return if (items != null)
            Result.success(items)
        else Result.failure(Exception("Каталог предметов недоступен в офлайн-режиме"))
    }

    fun getSeller(sellerId: Long): Result<SellerDto> =
        Result.failure(Exception("Торговцы недоступны в офлайн-режиме"))

    fun currentStoryData(): Result<StoryData> = runCatching { state }

    fun resetData(): Result<StoryData> = runCatching {
        state.money = INITIAL_MONEY
        state.parameters.clear()
        state.resetItemLists()
        resetRelations(state)
        persist()
        state
    }

    fun syncCommands(commands: Map<String, List<String>>): Result<StoryData> = runCatching {
        Timber.i("Offline sync, команды: $commands")
        engine.operateActions(commands, state)
        persist()
        state
    }

    fun applyCommandBlock(block: CommandBlock): Result<StoryData> =
        syncCommands(block.actions ?: emptyMap())

    private fun resetRelations(state: StoryData) {
        val relations = state.relations ?: GangRelationDto().also { state.relations = it }
        relations.loners = 0
        relations.bandits = 0
        relations.military = 0
        relations.liberty = 0
        relations.duty = 0
        relations.monolith = 0
        relations.mercenaries = 0
        relations.scientists = 0
        relations.clearSky = 0
    }

    private fun StoryData.resetItemLists() {
        armors.clear()
        bullets.clear()
        weapons.clear()
        medicines.clear()
        artifacts.clear()
        detectors.clear()
        items.clear()
    }

    private fun seedState(): StoryData = StoryData().apply {
        name = ""
        nickname = "Сталкер-одиночка"
        login = GUEST_LOGIN
        avatar = "0"
        role = StoryData.RoleEnum.USER
        pdaId = 10000 + Random().nextInt(89999)
        money = INITIAL_MONEY
        xp = 0
        gang = StoryData.GangEnum.LONERS
        relations = GangRelationDto().apply {
            loners = 0
            bandits = 0
            military = 0
            liberty = 0
            duty = 0
            monolith = 0
            mercenaries = 0
            scientists = 0
            clearSky = 0
        }
        parameters = ArrayList()
        storyStates = ArrayList()
        armors = ArrayList()
        artifacts = ArrayList()
        detectors = ArrayList()
        medicines = ArrayList()
        weapons = ArrayList()
        bullets = ArrayList()
        items = ArrayList()
        setChatBan(false)
        // A fresh player lands inside the prologue with no prerequisites,
        // mirroring what the backend gives an account that just registered.
        storyStates.add(
            StoryStateDto().apply {
                setCurrent(true)
                setOver(false)
                storyId = content.story()?.id?.toInt() ?: 1
                chapterId = 1
                stageId = 0
            }
        )
    }

    companion object {
        private const val STORE_KEY = "story"
        private const val GUEST_LOGIN = "offline"
        private const val INITIAL_MONEY = 500
    }
}
