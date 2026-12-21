package com.kimdev.petmap.data.update

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kimdev.petmap.data.local.FavoriteBackup
import com.kimdev.petmap.data.local.PetMapDatabase
import com.kimdev.petmap.data.local.PlaceFts
import com.kimdev.petmap.data.local.entity.FavoriteEntity
import com.kimdev.petmap.data.local.entity.MetaEntity
import com.kimdev.petmap.data.remote.DataDownloader
import com.kimdev.petmap.data.remote.UrlDataDownloader
import com.kimdev.petmap.data.repository.PlaceRepositoryImpl
import com.kimdev.petmap.domain.model.DataUpdateResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPOutputStream

/**
 * 원격 데이터 갱신 계약 (실기기): 실제 에셋 DB 를 변형해 file:// "원격"으로 게시하고 교체를 검증한다.
 *  - 새 데이터면 places·FTS·meta 가 통째로 바뀌고 즐겨찾기는 남는다.
 *  - 매니페스트 없음/같은 기준일 → 받지 않음.
 *  - 더 이른 기준일 → 받지 않음(되돌아가지 않는다).
 *  - 같은 기준일의 다음 판(판 번호 data_revision 이 더 큼) → 받는다. 같은 판 → 받지 않음. 매니페스트와 DB 의 판 번호가 다르면 실패.
 *  - SHA-256·identity_hash 불일치, 장소 수 급감 → 실패하고 기존 데이터 유지.
 *  - 매니페스트와 내용이 다름(파일 크기·기준일·장소 수), FTS 색인 행 수 어긋남, 깨진 DB 파일 → 실패하고 기존 데이터 유지.
 *  - 다운로드 중 취소 → 곧바로 멈추고 기존 데이터 유지, 다음 갱신은 정상.
 *  - 교체 트랜잭션 도중 취소·실패 → 롤백되어 places·FTS·meta 가 모두 이전 그대로(조인 포함), 다음 갱신은 정상.
 *  - 교체 커밋 직후 취소 → 데이터는 새것이고, id 가 바뀐 장소의 즐겨찾기도 그 자리에서 새 id 로 이어진다.
 */
@RunWith(AndroidJUnit4::class)
class PlaceDataUpdaterImplTest {

    private lateinit var context: Context
    private lateinit var db: PetMapDatabase
    private lateinit var updater: PlaceDataUpdaterImpl
    private lateinit var remoteRoot: File
    private lateinit var mirrorFile: File
    private lateinit var identityHash: String
    private lateinit var assetDate: LocalDate

    /** 에셋의 판 번호(없으면 0). 같은 날 다시 빌드한 에셋은 1 이상이다 — 테스트는 이 값에 기대지 않고 상대값으로 게시한다 */
    private var assetRevision = 0
    private var assetCount = 0L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(TEST_DB)
        db = Room.databaseBuilder(context, PetMapDatabase::class.java, TEST_DB)
            .createFromAsset("petmap.db")
            .build()
        remoteRoot = File(context.cacheDir, "updater_test_remote").apply { deleteRecursively(); mkdirs() }
        mirrorFile = File(context.cacheDir, "favorites_backup_updater_test.json").also { it.delete() }
        val repo = PlaceRepositoryImpl(
            db.placeDao(), db.favoriteDao(), db.metaDao(), FavoriteBackup(mirrorFile), Dispatchers.IO,
        )
        updater = PlaceDataUpdaterImpl(
            context, db, UrlDataDownloader(), repo, "file://${remoteRoot.path}/", Dispatchers.IO,
        )
        val live = db.openHelper.writableDatabase
        identityHash = live.query("SELECT identity_hash FROM room_master_table").use { it.moveToFirst(); it.getString(0) }
        assetCount = live.query("SELECT COUNT(*) FROM places").use { it.moveToFirst(); it.getLong(0) }
        assetDate = runBlocking { LocalDate.parse(db.metaDao().get(MetaEntity.KEY_DATA_DATE)) }
        assetRevision = runBlocking { db.metaDao().get(MetaEntity.KEY_DATA_REVISION)?.toIntOrNull() ?: 0 }
    }

    @After
    fun tearDown() {
        db.close()
        context.deleteDatabase(TEST_DB)
        remoteRoot.deleteRecursively()
        mirrorFile.delete()
    }

    @Test
    fun newerData_replacesPlacesFtsAndMeta_keepsFavorites() = runBlocking {
        db.favoriteDao().insert(FavoriteEntity("fav-1", "내 즐겨찾기", "CAFE", "서울", 37.5, 127.0, null, memo = "메모"))
        publish(NEW_DATE) { src ->
            // 첫 장소 이름 변경(+FTS 색인 동기화), 10곳 삭제
            src.execSQL("UPDATE places SET name = ? WHERE rowid = (SELECT MIN(rowid) FROM places)", arrayOf(RENAMED))
            src.execSQL(
                "UPDATE places_fts SET name = ? WHERE docid = (SELECT MIN(rowid) FROM places)",
                arrayOf(PlaceFts.index(RENAMED)),
            )
            src.execSQL("DELETE FROM places_fts WHERE docid IN (SELECT rowid FROM places ORDER BY rowid DESC LIMIT 10)")
            src.execSQL("DELETE FROM places WHERE rowid IN (SELECT rowid FROM places ORDER BY rowid DESC LIMIT 10)")
        }

        val result = updater.update()

        assertEquals(DataUpdateResult.Updated(NEW_DATE, (assetCount - 10).toInt()), result)
        assertEquals(assetCount - 10, db.placeDao().count().toLong())
        assertEquals(NEW_DATE.toString(), db.metaDao().get(MetaEntity.KEY_DATA_DATE))
        // FTS 조인(docid == rowid)이 새 데이터에서도 맞는다
        val hits = db.openHelper.writableDatabase.query(
            "SELECT places.name FROM places JOIN places_fts ON places.rowid = places_fts.docid " +
                "WHERE places_fts MATCH ?",
            arrayOf(PlaceFts.match(RENAMED)),
        ).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
        assertEquals(listOf(RENAMED), hits)
        // 즐겨찾기·메모는 그대로
        assertEquals("메모", db.favoriteDao().getById("fav-1")?.memo)
        // 작업 파일 정리
        assertTrue(File(context.cacheDir, "data_update").exists().not())
        // 교체 후 정리: FTS 세그먼트는 optimize 로 하나로 합쳐지고(옛 색인의 삭제 표시가 남지 않음),
        // 큰 트랜잭션으로 불어난 WAL 은 TRUNCATE 체크포인트로 줄어든다
        val segments = db.openHelper.writableDatabase.query("SELECT COUNT(*) FROM ${PlaceFts.TABLE}_segdir")
            .use { it.moveToFirst(); it.getLong(0) }
        assertEquals(1L, segments)
        val wal = File(context.getDatabasePath(TEST_DB).path + "-wal")
        assertTrue("WAL ${wal.length()}B", wal.length() < 1024 * 1024)

        // 같은 기준일이 됐으니 다시 받지 않는다
        assertEquals(DataUpdateResult.UpToDate, updater.update())
    }

    @Test
    fun noManifest_isUpToDate() = runBlocking {
        assertEquals(DataUpdateResult.UpToDate, updater.update())
        assertEquals(assetCount, db.placeDao().count().toLong())
    }

    @Test
    fun sameDate_isUpToDate_withoutDownloading() = runBlocking {
        publish(assetDate) {}
        // 파일을 지워도 결과가 같다 → 기준일 비교만으로 끝나고 내려받지 않는다
        File(remoteRoot, identityHash).listFiles { f -> f.name.endsWith(".gz") }!!.forEach { it.delete() }
        assertEquals(DataUpdateResult.UpToDate, updater.update())
    }

    @Test
    fun olderDate_isUpToDate() = runBlocking {
        publish(assetDate.minusDays(1)) {}
        assertEquals(DataUpdateResult.UpToDate, updater.update())
        assertEquals(assetDate.toString(), db.metaDao().get(MetaEntity.KEY_DATA_DATE))
    }

    @Test
    fun sameDateHigherRevision_isDownloaded_thenUpToDate() = runBlocking {
        // 같은 날짜의 다음 판을 받는다
        val next = assetRevision + 1
        publish(assetDate, revision = next) { src -> rename(src, RENAMED) }
        assertEquals(DataUpdateResult.Updated(assetDate, assetCount.toInt()), updater.update())
        assertEquals(next.toString(), db.metaDao().get(MetaEntity.KEY_DATA_REVISION))
        assertEquals(listOf(RENAMED), search(RENAMED))
        // 같은 판은 다시 받지 않는다
        assertEquals(DataUpdateResult.UpToDate, updater.update())

        // 같은 날 한 번 더 고친 판
        publish(assetDate, revision = next + 1) { src -> rename(src, RENAMED_AGAIN) }
        assertEquals(DataUpdateResult.Updated(assetDate, assetCount.toInt()), updater.update())
        assertEquals((next + 1).toString(), db.metaDao().get(MetaEntity.KEY_DATA_REVISION))
        assertEquals(assetDate.toString(), db.metaDao().get(MetaEntity.KEY_DATA_DATE))
        assertEquals(listOf(RENAMED_AGAIN), search(RENAMED_AGAIN))

        // 앞 판으로 되돌아가지 않는다
        publish(assetDate, revision = next) {}
        assertEquals(DataUpdateResult.UpToDate, updater.update())
        assertEquals(listOf(RENAMED_AGAIN), search(RENAMED_AGAIN))
    }

    @Test
    fun revisionMismatch_failsAndKeepsData() = runBlocking {
        // 매니페스트가 말하는 판과 DB 안의 판이 다르다 → 받으면 매일 다시 받게 되므로 거부
        publish(assetDate, revision = assetRevision + 1, manifest = { it.copy(revision = assetRevision + 2) }) {}
        assertFailedAndUnchanged()
    }

    @Test
    fun sizeMismatch_failsAndKeepsData() = runBlocking {
        // 실제 파일이 매니페스트보다 작다(잘린 업로드). 더 큰 쪽은 다운로드 상한에서 걸린다
        publish(NEW_DATE, manifest = { it.copy(size = it.size + 1) }) {}
        assertFailedAndUnchanged()
    }

    @Test
    fun largerThanManifest_failsAndKeepsData() = runBlocking {
        publish(NEW_DATE, manifest = { it.copy(size = it.size - 1) }) {}
        assertFailedAndUnchanged()
    }

    @Test
    fun dataDateMismatch_failsAndKeepsData() = runBlocking {
        // 매니페스트만 새 날짜이고 DB 안의 기준일은 다르다 → 받으면 매번 다시 받게 되므로 거부
        publish(NEW_DATE, manifest = { it.copy(date = NEW_DATE.plusDays(1)) }) {}
        assertFailedAndUnchanged()
    }

    @Test
    fun placeCountMismatch_failsAndKeepsData() = runBlocking {
        publish(NEW_DATE, manifest = { it.copy(placeCount = it.placeCount + 1) }) {}
        assertFailedAndUnchanged()
    }

    @Test
    fun ftsRowCountMismatch_failsAndKeepsData() = runBlocking {
        // 색인만 일부 빠진 DB — 받으면 그 장소들이 검색에서 사라진다
        publish(NEW_DATE) { src ->
            src.execSQL("DELETE FROM places_fts WHERE docid IN (SELECT rowid FROM places ORDER BY rowid LIMIT 5)")
        }
        assertFailedAndUnchanged()
    }

    @Test
    fun corruptDatabaseFile_failsAndKeepsData() = runBlocking {
        // SHA 는 맞지만(게시 시점에 이미 깨진 파일) SQLite 로 읽히지 않는다
        publish(NEW_DATE, corrupt = true) {}
        assertFailedAndUnchanged()
        // 실패 뒤에도 작업 파일은 남지 않는다
        assertTrue(File(context.cacheDir, "data_update").exists().not())
    }

    @Test
    fun shaMismatch_failsAndKeepsData() = runBlocking {
        publish(NEW_DATE, sha256 = "0".repeat(64)) {}
        assertFailedAndUnchanged()
    }

    @Test
    fun identityHashMismatch_failsAndKeepsData() = runBlocking {
        publish(NEW_DATE) { src -> src.execSQL("UPDATE room_master_table SET identity_hash = 'other'") }
        assertFailedAndUnchanged()
    }

    @Test
    fun drasticShrink_failsAndKeepsData() = runBlocking {
        publish(NEW_DATE) { src ->
            src.execSQL("DELETE FROM places WHERE rowid > 100")
            src.execSQL("DELETE FROM places_fts WHERE docid > 100")
        }
        assertFailedAndUnchanged()
    }

    @Test
    fun cancelDuringDownload_stopsPromptlyAndKeepsData() = runBlocking {
        publish(NEW_DATE) {}
        val started = CountDownLatch(1)
        // 다운로드가 끝나지 않는 원격: 인터럽트(=취소)로만 빠져나온다
        val stuck = object : DataDownloader {
            private val real = UrlDataDownloader()
            override fun fetchText(url: String, maxBytes: Int) = real.fetchText(url, maxBytes)
            override fun download(url: String, dest: File, maxBytes: Long) {
                started.countDown()
                while (true) Thread.sleep(50)
            }
        }
        val repo = PlaceRepositoryImpl(
            db.placeDao(), db.favoriteDao(), db.metaDao(), FavoriteBackup(mirrorFile), Dispatchers.IO,
        )
        val cancellable = PlaceDataUpdaterImpl(
            context, db, stuck, repo, "file://${remoteRoot.path}/", Dispatchers.IO,
        )
        val job = launch(Dispatchers.Default) { cancellable.update() }
        assertTrue(started.await(10, TimeUnit.SECONDS))
        job.cancel()
        withTimeout(5_000) { job.join() }

        assertTrue(job.isCancelled)
        assertEquals(assetCount, db.placeDao().count().toLong())
        assertEquals(assetDate.toString(), db.metaDao().get(MetaEntity.KEY_DATA_DATE))
        assertTrue(File(context.cacheDir, "data_update").exists().not())
        // 취소 뒤에도 잠금이 풀려 다음 갱신이 정상 동작한다
        assertEquals(DataUpdateResult.Updated(NEW_DATE, assetCount.toInt()), updater.update())
    }

    @Test
    fun cancelDuringReplaceTransaction_rollsBackEverything() = runBlocking {
        publish(NEW_DATE) { src ->
            src.execSQL("UPDATE places SET name = ? WHERE rowid = (SELECT MIN(rowid) FROM places)", arrayOf(RENAMED))
            src.execSQL(
                "UPDATE places_fts SET name = ? WHERE docid = (SELECT MIN(rowid) FROM places)",
                arrayOf(PlaceFts.index(RENAMED)),
            )
        }
        val before = snapshot()
        val reached = CountDownLatch(1)
        // places 는 이미 비우고 절반쯤 다시 채운 시점(DELETE 3개 + 복사 중)에 멈춰 선다 — 여기서 취소되면
        // 커밋 없이 롤백돼야 한다. sleep 은 인터럽트(=취소)로만 깨어난다.
        updater.beforeCopyRow = { table, row ->
            if (table == "places" && row == assetCount / 2) {
                reached.countDown()
                while (true) Thread.sleep(50)
            }
        }
        val job = launch(Dispatchers.Default) { updater.update() }
        assertTrue("교체 트랜잭션에 들어가지 못함", reached.await(60, TimeUnit.SECONDS))
        job.cancel()
        withTimeout(10_000) { job.join() }

        assertTrue(job.isCancelled)
        assertEquals(before, snapshot())
        assertTrue(File(context.cacheDir, "data_update").exists().not())

        // 잠금·트랜잭션이 남지 않아 다음 갱신은 정상 교체된다
        updater.beforeCopyRow = null
        assertEquals(DataUpdateResult.Updated(NEW_DATE, assetCount.toInt()), updater.update())
        assertEquals(listOf(RENAMED), search(RENAMED))
    }

    @Test
    fun cancelRightAfterCommit_stillRelinksFavoritesToNewIds() = runBlocking {
        // 새 데이터에서 첫 장소의 id 가 바뀐다 — 옛 id 로 담아 둔 즐겨찾기는 교체 뒤 "빠진 장소"가 된다
        val live = db.openHelper.writableDatabase
        val favorite = live.query(
            "SELECT id, name, category, roadAddress, lat, lng FROM places ORDER BY rowid LIMIT 1",
        ).use { c ->
            c.moveToFirst()
            FavoriteEntity(c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getDouble(4), c.getDouble(5), null, memo = "메모")
        }
        db.favoriteDao().insert(favorite)
        publish(NEW_DATE) { src ->
            src.execSQL("UPDATE places SET id = ? WHERE rowid = (SELECT MIN(rowid) FROM places)", arrayOf(MOVED_ID))
        }
        val committed = CountDownLatch(1)
        // 교체가 커밋된 직후에 멈춰 선다 — 여기서 취소되면 update 는 취소로 끝나지만 데이터는 이미 새것이다
        updater.afterReplace = {
            committed.countDown()
            while (true) Thread.sleep(50)
        }
        val job = launch(Dispatchers.Default) { updater.update() }
        assertTrue("교체가 끝나지 않음", committed.await(120, TimeUnit.SECONDS))
        job.cancel()
        withTimeout(30_000) { job.join() }
        updater.afterReplace = null

        assertTrue(job.isCancelled)
        assertEquals(NEW_DATE.toString(), db.metaDao().get(MetaEntity.KEY_DATA_DATE))
        // 다음 앱 시작을 기다리지 않고 곧바로 새 id 로 이어져 있다(메모 유지)
        assertEquals(null, db.favoriteDao().getById(favorite.id))
        assertEquals("메모", db.favoriteDao().getById(MOVED_ID)?.memo)
        assertTrue(File(context.cacheDir, "data_update").exists().not())
    }

    @Test
    fun failureDuringReplaceTransaction_rollsBackAndReportsFailed() = runBlocking {
        publish(NEW_DATE) {}
        val before = snapshot()
        // places 를 다 옮기고 FTS 색인을 옮기는 도중 실패 — places 만 새것, 색인은 반쯤인 상태가 커밋되면
        // 검색 조인이 깨진다. 통째로 롤백돼야 한다.
        updater.beforeCopyRow = { table, row ->
            if (table == PlaceFts.TABLE && row == 10L) throw java.io.IOException("디스크 가득 참(시뮬레이션)")
        }

        val result = updater.update()

        assertTrue("$result", result is DataUpdateResult.Failed)
        assertEquals(before, snapshot())
    }

    /** places·FTS·meta 의 관측 가능한 상태: 행 수, 기준일, docid 조인 일치 수, 첫 장소 이름과 그 이름의 검색 결과 */
    private suspend fun snapshot(): List<Any?> {
        val live = db.openHelper.writableDatabase
        fun long(sql: String) = live.query(sql).use { it.moveToFirst(); it.getLong(0) }
        val firstName = live.query("SELECT name FROM places ORDER BY rowid LIMIT 1").use { it.moveToFirst(); it.getString(0) }
        return listOf(
            long("SELECT COUNT(*) FROM places"),
            long("SELECT COUNT(*) FROM ${PlaceFts.TABLE}"),
            long("SELECT COUNT(*) FROM places JOIN ${PlaceFts.TABLE} ON places.rowid = ${PlaceFts.TABLE}.docid"),
            db.metaDao().get(MetaEntity.KEY_DATA_DATE),
            firstName,
            search(firstName),
        )
    }

    private fun search(name: String): List<String> = db.openHelper.writableDatabase.query(
        "SELECT places.name FROM places JOIN places_fts ON places.rowid = places_fts.docid " +
            "WHERE places_fts MATCH ? AND places.name = ?",
        arrayOf(PlaceFts.match(name), name),
    ).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }

    private suspend fun assertFailedAndUnchanged() {
        val result = updater.update()
        assertTrue("$result", result is DataUpdateResult.Failed)
        assertEquals(assetCount, db.placeDao().count().toLong())
        assertEquals(assetDate.toString(), db.metaDao().get(MetaEntity.KEY_DATA_DATE))
    }

    /**
     * 에셋 DB 사본을 [edit] 로 변형하고 기준일을 [date] 로 바꿔 tools/publish_db.py 와 같은 구조로 게시한다.
     * [sha256] 을 주면 매니페스트에 그 값을 적는다(무결성 실패 시뮬레이션).
     */
    private fun publish(
        date: LocalDate,
        sha256: String? = null,
        corrupt: Boolean = false,
        revision: Int? = null,
        manifest: (ManifestFields) -> ManifestFields = { it },
        edit: (SQLiteDatabase) -> Unit,
    ) {
        val dir = File(remoteRoot, identityHash).apply { mkdirs() }
        val dbFile = File(remoteRoot, "candidate.db")
        context.assets.open("petmap.db").use { input -> dbFile.outputStream().use { input.copyTo(it) } }
        SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READWRITE).use { src ->
            src.execSQL("UPDATE meta SET `value` = ? WHERE `key` = ?", arrayOf(date.toString(), MetaEntity.KEY_DATA_DATE))
            if (revision != null) {
                src.execSQL(
                    "INSERT OR REPLACE INTO meta (`key`, `value`) VALUES (?, ?)",
                    arrayOf(MetaEntity.KEY_DATA_REVISION, revision.toString()),
                )
            } else {
                // 판 번호 없는 게시본(매니페스트에도 필드가 없다). 에셋이 물려준 판 번호를 남기면 매니페스트(0)와 어긋난다.
                src.execSQL("DELETE FROM meta WHERE `key` = ?", arrayOf(MetaEntity.KEY_DATA_REVISION))
            }
            edit(src)
        }
        val placeCount = SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READONLY).use { src ->
            src.rawQuery("SELECT COUNT(*) FROM places", null).use { it.moveToFirst(); it.getInt(0) }
        }
        if (corrupt) {
            // 헤더 뒤 앞쪽 페이지들을 쓰레기 값으로 덮는다
            java.io.RandomAccessFile(dbFile, "rw").use { f ->
                f.seek(100)
                f.write(ByteArray(64 * 1024) { 0x5A })
            }
        }
        val name = "petmap-$date.db.gz"
        val gz = File(dir, name)
        GZIPOutputStream(gz.outputStream()).use { out -> dbFile.inputStream().use { it.copyTo(out) } }
        dbFile.delete()
        val sha = sha256 ?: MessageDigest.getInstance("SHA-256").digest(gz.readBytes())
            .joinToString("") { "%02x".format(it) }
        val m = manifest(ManifestFields(date, gz.length(), placeCount, revision))
        // 판 번호를 주지 않으면 필드 자체를 뺀다(리비전 도입 전 게시본과 같은 모양)
        val revisionField = m.revision?.let { ""","revision":$it""" }.orEmpty()
        File(dir, "manifest.json").writeText(
            """{"dataDate":"${m.date}","file":"$name","sha256":"$sha","size":${m.size},"placeCount":${m.placeCount}$revisionField}""",
        )
    }

    /** 첫 장소 이름을 바꾼다(+FTS 색인 동기화) — 어느 판을 받았는지 가리는 표식 */
    private fun rename(src: SQLiteDatabase, name: String) {
        src.execSQL("UPDATE places SET name = ? WHERE rowid = (SELECT MIN(rowid) FROM places)", arrayOf(name))
        src.execSQL(
            "UPDATE places_fts SET name = ? WHERE docid = (SELECT MIN(rowid) FROM places)",
            arrayOf(PlaceFts.index(name)),
        )
    }

    /** 매니페스트에 적을 값 — 테스트가 실제 파일과 어긋나게 바꿔 검증 분기를 탄다 */
    private data class ManifestFields(val date: LocalDate, val size: Long, val placeCount: Int, val revision: Int?)

    private companion object {
        const val TEST_DB = "updater-test.db"
        const val RENAMED = "원격갱신테스트장소"
        const val MOVED_ID = "updater-test-moved-id"
        const val RENAMED_AGAIN = "원격갱신둘째판장소"
        val NEW_DATE: LocalDate = LocalDate.of(2099, 1, 1)
    }
}
