package ru.citeck.ecos.uiserv.domain.board.api.records.mixin

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import ru.citeck.ecos.commons.data.MLText
import ru.citeck.ecos.context.lib.auth.AuthContext
import ru.citeck.ecos.context.lib.auth.AuthRole
import ru.citeck.ecos.model.lib.workspace.IdInWs
import ru.citeck.ecos.model.lib.workspace.WorkspaceService
import ru.citeck.ecos.records3.RecordsService
import ru.citeck.ecos.records3.record.atts.value.AttValueCtx
import ru.citeck.ecos.uiserv.Application
import ru.citeck.ecos.uiserv.domain.board.api.records.BoardRecordsDao
import ru.citeck.ecos.uiserv.domain.board.dto.BoardDef
import ru.citeck.ecos.uiserv.domain.board.dto.BoardWithMeta
import ru.citeck.ecos.uiserv.domain.board.service.BoardService
import ru.citeck.ecos.uiserv.domain.journal.api.records.JournalRecordsDao
import ru.citeck.ecos.uiserv.domain.journal.api.records.ResolvedJournalRecordsDao
import ru.citeck.ecos.uiserv.domain.journal.dto.JournalDef
import ru.citeck.ecos.uiserv.domain.journal.service.JournalService
import ru.citeck.ecos.webapp.api.constants.AppName
import ru.citeck.ecos.webapp.api.entity.EntityRef
import ru.citeck.ecos.webapp.lib.spring.context.WorkspaceApiMock
import ru.citeck.ecos.webapp.lib.spring.test.extension.EcosSpringExtension

@ExtendWith(EcosSpringExtension::class)
@SpringBootTest(classes = [Application::class])
class BoardMixinTest {

    companion object {
        private const val JOURNAL_ID = "coredev725-journal"
        private const val PRIVATE_ONLY_JOURNAL_ID = "coredev725-private-only-journal"
        private const val EMPTY_JOURNAL_ID = "coredev725-empty-journal"
        private const val SCOPED_JOURNAL_ID = "coredev725-scoped-journal"

        private const val WS_A = "coredev725-ws-a"
        private const val WS_B = "coredev725-ws-b"
        private const val WS_PRIVATE = "coredev725-ws-private"

        private const val BOARD_GLOBAL = "coredev725-board-global"
        private const val BOARD_DEFAULT = "coredev725-board-default"
        private const val BOARD_WS_A = "coredev725-board-ws-a"
        private const val BOARD_WS_B = "coredev725-board-ws-b"
        private const val BOARD_PRIVATE = "coredev725-board-private"
        private const val BOARD_PRIVATE_ONLY = "coredev725-board-private-only"
        private const val BOARD_SCOPED_A = "coredev725-board-scoped-a"
        private const val BOARD_SCOPED_PRIVATE = "coredev725-board-scoped-private"

        private const val PLAIN_USER = "coredev725-plain-user"
        private const val MULTI_WS_USER = "coredev725-multi-ws-user"
    }

    @Autowired
    private lateinit var boardService: BoardService

    @Autowired
    private lateinit var boardRecordsDao: BoardRecordsDao

    @Autowired
    private lateinit var journalService: JournalService

    @Autowired
    private lateinit var recordsService: RecordsService

    @Autowired
    private lateinit var workspaceService: WorkspaceService

    @Autowired
    private lateinit var workspaceApiMock: WorkspaceApiMock

    private val createdBoards = mutableListOf<IdInWs>()
    private val createdJournals = mutableListOf<IdInWs>()

    @BeforeEach
    fun setUp() {
        workspaceApiMock.clear()
        workspaceApiMock.addMember(WS_A, MULTI_WS_USER)
        workspaceApiMock.addMember(WS_B, MULTI_WS_USER)

        AuthContext.runAsSystem {
            saveJournal(JOURNAL_ID, "")
            saveJournal(PRIVATE_ONLY_JOURNAL_ID, "")
            saveJournal(EMPTY_JOURNAL_ID, "")
            saveJournal(SCOPED_JOURNAL_ID, WS_A)

            val mainJournalRef = EntityRef.create(AppName.UISERV, JournalRecordsDao.ID, JOURNAL_ID)
            // Save in a specific order to verify DESC-by-id ordering is preserved after filtering.
            saveBoard(BOARD_GLOBAL, "", mainJournalRef, "Global Board")
            saveBoard(BOARD_WS_A, WS_A, mainJournalRef, "WS A Board")
            saveBoard(BOARD_PRIVATE, WS_PRIVATE, mainJournalRef, "Private Board")
            saveBoard(BOARD_WS_B, WS_B, mainJournalRef, "WS B Board")
            saveBoard(BOARD_DEFAULT, "default", mainJournalRef, "Default Board")

            val privateOnlyJournalRef = EntityRef.create(AppName.UISERV, JournalRecordsDao.ID, PRIVATE_ONLY_JOURNAL_ID)
            saveBoard(BOARD_PRIVATE_ONLY, WS_PRIVATE, privateOnlyJournalRef, "Private Only Board")

            val scopedJournalLocalId = workspaceService.addWsPrefixToId(SCOPED_JOURNAL_ID, WS_A)
            val scopedJournalRef = EntityRef.create(AppName.UISERV, JournalRecordsDao.ID, scopedJournalLocalId)
            saveBoard(BOARD_SCOPED_A, WS_A, scopedJournalRef, "Scoped WS A Board")
            saveBoard(BOARD_SCOPED_PRIVATE, WS_PRIVATE, scopedJournalRef, "Scoped Private Board")
        }
    }

    @AfterEach
    fun tearDown() {
        AuthContext.runAsSystem {
            createdBoards.forEach { boardService.delete(it) }
            createdBoards.clear()
            createdJournals.forEach { journalService.delete(it) }
            createdJournals.clear()
        }
        workspaceApiMock.clear()
    }

    @Test
    fun `regular user without private workspace access sees only global boards`() {
        val refs = AuthContext.runAs(PLAIN_USER, listOf(AuthRole.USER)) {
            getBoardRefs(JOURNAL_ID)
        }

        assertThat(refs).containsExactly(
            boardRef(BOARD_DEFAULT, ""),
            boardRef(BOARD_GLOBAL, "")
        )
    }

    @Test
    fun `multi-workspace member sees boards from member workspaces and global boards in preserved order`() {
        val refs = AuthContext.runAs(MULTI_WS_USER, listOf(AuthRole.USER)) {
            getBoardRefs(JOURNAL_ID)
        }

        assertThat(refs).containsExactly(
            boardRef(BOARD_DEFAULT, ""),
            boardRef(BOARD_WS_B, WS_B),
            boardRef(BOARD_WS_A, WS_A),
            boardRef(BOARD_GLOBAL, "")
        )
        assertThat(refs.map { it.getLocalId() }).containsExactly(
            BOARD_DEFAULT,
            "$WS_B:$BOARD_WS_B",
            "$WS_A:$BOARD_WS_A",
            BOARD_GLOBAL
        )
    }

    @Test
    fun `admin user sees all boards including private workspace boards in preserved order`() {
        val refs = AuthContext.runAs("admin", listOf(AuthRole.ADMIN)) {
            getBoardRefs(JOURNAL_ID)
        }

        assertThat(refs).containsExactly(
            boardRef(BOARD_DEFAULT, ""),
            boardRef(BOARD_WS_B, WS_B),
            boardRef(BOARD_PRIVATE, WS_PRIVATE),
            boardRef(BOARD_WS_A, WS_A),
            boardRef(BOARD_GLOBAL, "")
        )
    }

    @Test
    fun `system user sees all boards including private workspace boards in preserved order`() {
        val refs = AuthContext.runAsSystem {
            getBoardRefs(JOURNAL_ID)
        }

        assertThat(refs).containsExactly(
            boardRef(BOARD_DEFAULT, ""),
            boardRef(BOARD_WS_B, WS_B),
            boardRef(BOARD_PRIVATE, WS_PRIVATE),
            boardRef(BOARD_WS_A, WS_A),
            boardRef(BOARD_GLOBAL, "")
        )
    }

    @Test
    fun `empty result when user has no readable boards for journal`() {
        val plainUserRefs = AuthContext.runAs(PLAIN_USER, listOf(AuthRole.USER)) {
            getBoardRefs(PRIVATE_ONLY_JOURNAL_ID)
        }
        assertThat(plainUserRefs).isEmpty()

        val multiUserRefs = AuthContext.runAs(MULTI_WS_USER, listOf(AuthRole.USER)) {
            getBoardRefs(PRIVATE_ONLY_JOURNAL_ID)
        }
        assertThat(multiUserRefs).isEmpty()

        val emptyJournalRefs = AuthContext.runAs("admin", listOf(AuthRole.ADMIN)) {
            getBoardRefs(EMPTY_JOURNAL_ID)
        }
        assertThat(emptyJournalRefs).isEmpty()

        val adminRefs = AuthContext.runAs("admin", listOf(AuthRole.ADMIN)) {
            getBoardRefs(PRIVATE_ONLY_JOURNAL_ID)
        }
        assertThat(adminRefs).containsExactly(boardRef(BOARD_PRIVATE_ONLY, WS_PRIVATE))
    }

    @Test
    fun `boardRefs are consistent with BoardRecordsDao getRecordAtts and BoardService getBoardsForJournal stays unfiltered`() {
        val actors = listOf(
            "plain" to { block: () -> Unit -> AuthContext.runAs(PLAIN_USER, listOf(AuthRole.USER), block) },
            "multi" to { block: () -> Unit -> AuthContext.runAs(MULTI_WS_USER, listOf(AuthRole.USER), block) },
            "admin" to { block: () -> Unit -> AuthContext.runAs("admin", listOf(AuthRole.ADMIN), block) },
            "system" to { block: () -> Unit -> AuthContext.runAsSystem(block) }
        )

        for ((actorName, runAsActor) in actors) {
            runAsActor {
                // BoardService.getBoardsForJournal contract must remain unchanged (returns all 5 boards).
                val allBoards = boardService.getBoardsForJournal(JOURNAL_ID)
                assertThat(allBoards)
                    .describedAs("Unfiltered service boards for $actorName")
                    .hasSize(5)

                val allBoardRefs = allBoards.map {
                    boardRef(it.boardDef.id, it.boardDef.workspace)
                }
                val expectedReadableRefs = allBoardRefs.filter { ref ->
                    boardRecordsDao.getRecordAtts(ref.getLocalId()) != null
                }
                val unreadableRefs = allBoardRefs.filterNot { it in expectedReadableRefs }

                val mixinRefs = getBoardRefs(JOURNAL_ID)

                assertThat(mixinRefs)
                    .describedAs("BoardMixin.boardRefs consistency with BoardRecordsDao for $actorName")
                    .containsExactlyElementsOf(expectedReadableRefs)

                // Every returned ref is actually readable via RecordsService with a non-empty display name.
                mixinRefs.forEach { ref ->
                    assertThat(recordsService.getAtt(ref, "?disp").asText())
                        .describedAs("Display name of readable board $ref for $actorName")
                        .isNotBlank()
                }

                // Every excluded ref is indeed unreadable via BoardRecordsDao.getRecordAtts.
                unreadableRefs.forEach { ref ->
                    assertThat(boardRecordsDao.getRecordAtts(ref.getLocalId()))
                        .describedAs("Unreadable board $ref for $actorName")
                        .isNull()
                }
            }
        }
    }

    @Test
    fun `workspace-scoped journal filters out unreadable boards from other private workspaces`() {
        val scopedJournalLocalId = workspaceService.addWsPrefixToId(SCOPED_JOURNAL_ID, WS_A)

        val multiUserRefs = AuthContext.runAs(MULTI_WS_USER, listOf(AuthRole.USER)) {
            getBoardRefs(scopedJournalLocalId)
        }
        assertThat(multiUserRefs).containsExactly(boardRef(BOARD_SCOPED_A, WS_A))

        val adminRefs = AuthContext.runAs("admin", listOf(AuthRole.ADMIN)) {
            getBoardRefs(scopedJournalLocalId)
        }
        assertThat(adminRefs).containsExactly(
            boardRef(BOARD_SCOPED_PRIVATE, WS_PRIVATE),
            boardRef(BOARD_SCOPED_A, WS_A)
        )
    }

    @Test
    fun `direct BoardMixin handles empty default admin and private workspaces while preserving order`() {
        val mockedBoardService = mock<BoardService>()
        val mockedResolvedJournalDao = mock<ResolvedJournalRecordsDao>()
        val attValueCtx = mock<AttValueCtx>()
        whenever(attValueCtx.getLocalId()).thenReturn("direct-journal")

        val boards = listOf(
            boardWithMeta("b-empty", ""),
            boardWithMeta("b-private", WS_PRIVATE),
            boardWithMeta("b-ws-a", WS_A),
            boardWithMeta("b-default", "default"),
            boardWithMeta("b-admin-ws", "admin\$admin")
        )
        whenever(mockedBoardService.getBoardsForJournal("direct-journal")).thenReturn(boards)

        val mixin = BoardMixin(mockedBoardService, mockedResolvedJournalDao, workspaceService)

        val userRefs = AuthContext.runAs(MULTI_WS_USER, listOf(AuthRole.USER)) {
            @Suppress("UNCHECKED_CAST")
            mixin.getAtt("boardRefs", attValueCtx) as List<EntityRef>
        }

        assertThat(userRefs).containsExactly(
            EntityRef.create(AppName.UISERV, BoardRecordsDao.ID, "b-empty"),
            EntityRef.create(AppName.UISERV, BoardRecordsDao.ID, "$WS_A:b-ws-a"),
            EntityRef.create(AppName.UISERV, BoardRecordsDao.ID, "b-default"),
            EntityRef.create(AppName.UISERV, BoardRecordsDao.ID, "b-admin-ws")
        )
    }

    private fun getBoardRefs(journalLocalId: String): List<EntityRef> {
        return recordsService.getAtt(
            EntityRef.create(AppName.UISERV, ResolvedJournalRecordsDao.ID, journalLocalId),
            "boardRefs[]?id"
        ).asStrList().map { EntityRef.valueOf(it) }
    }

    private fun boardRef(id: String, workspace: String): EntityRef {
        val localId = workspaceService.addWsPrefixToId(id, workspace)
        return EntityRef.create(AppName.UISERV, BoardRecordsDao.ID, localId)
    }

    private fun saveJournal(id: String, workspace: String) {
        val builder = JournalDef.create().withId(id)
        if (workspace.isNotBlank()) {
            builder.withWorkspace(workspace)
        }
        journalService.save(builder.build())
        createdJournals.add(IdInWs.create(workspace, id))
    }

    private fun saveBoard(id: String, workspace: String, journalRef: EntityRef, name: String) {
        val board = BoardDef(id)
        board.workspace = workspace
        board.journalRef = journalRef
        board.name = MLText(name)
        boardService.save(board)
        val storedWs = if (workspaceService.isWorkspaceWithGlobalEntities(workspace)) "" else workspace
        createdBoards.add(IdInWs.create(storedWs, id))
    }

    private fun boardWithMeta(id: String, workspace: String): BoardWithMeta {
        val boardDef = BoardDef(id)
        boardDef.workspace = workspace
        return BoardWithMeta(boardDef)
    }
}
