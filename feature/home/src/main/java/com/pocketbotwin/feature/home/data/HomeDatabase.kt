package com.pocketbotwin.feature.home.data

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "conversations")
data class ConversationEntity(@PrimaryKey val id: String, val title: String, val updatedAt: Long, val archived: Boolean, val revision: Long, val payload: String)

@Entity(tableName = "messages", foreignKeys = [ForeignKey(entity = ConversationEntity::class, parentColumns = ["id"], childColumns = ["conversationId"], onDelete = ForeignKey.CASCADE)], indices = [Index("conversationId"), Index("requestId")])
data class MessageEntity(@PrimaryKey val id: String, val conversationId: String, val createdAt: Long, val requestId: String?, val payload: String)

@Entity(tableName = "drafts", foreignKeys = [ForeignKey(entity = ConversationEntity::class, parentColumns = ["id"], childColumns = ["conversationId"], onDelete = ForeignKey.CASCADE)])
data class DraftEntity(@PrimaryKey val conversationId: String, val revision: Long, val payload: String)

@Entity(tableName = "runs", foreignKeys = [ForeignKey(entity = ConversationEntity::class, parentColumns = ["id"], childColumns = ["conversationId"], onDelete = ForeignKey.CASCADE)], indices = [Index("conversationId")])
data class RunEntity(@PrimaryKey val requestId: String, val conversationId: String, val state: String, val updatedAt: Long, val payload: String)

@Entity(tableName = "home_state")
data class HomeStateEntity(@PrimaryKey val key: String, val value: String)

@Entity(tableName = "attachments")
data class AttachmentEntity(@PrimaryKey val id: String, val payload: String)

@Entity(tableName = "session_mappings", primaryKeys = ["conversationId", "connectionId"])
data class SessionEntity(val conversationId: String, val connectionId: String, val payload: String)

@Dao
interface HomeDao {
    @Query("SELECT * FROM conversations ORDER BY updatedAt DESC, id") fun observeConversations(): Flow<List<ConversationEntity>>
    @Query("SELECT * FROM conversations WHERE id = :id") suspend fun conversation(id: String): ConversationEntity?
    @Upsert suspend fun putConversation(value: ConversationEntity)
    @Query("DELETE FROM conversations WHERE id = :id") suspend fun deleteConversation(id: String)
    @Query("SELECT * FROM messages WHERE conversationId = :id ORDER BY createdAt, id") fun observeMessages(id: String): Flow<List<MessageEntity>>
    @Query("SELECT * FROM messages WHERE conversationId = :id ORDER BY createdAt, id") suspend fun messages(id: String): List<MessageEntity>
    @Query("SELECT * FROM messages WHERE requestId = :requestId ORDER BY createdAt, id") suspend fun requestMessages(requestId: String): List<MessageEntity>
    @Query("DELETE FROM messages WHERE conversationId=:id") suspend fun deleteMessages(id:String)
    @Query("DELETE FROM messages WHERE conversationId=:id AND id LIKE 'shared-%'") suspend fun deleteSharedMessages(id:String)
    @Query("DELETE FROM messages WHERE conversationId=:id AND id LIKE 'shared-run-%'") suspend fun deleteSharedRunMessages(id:String)
    @Query("DELETE FROM messages WHERE requestId=:requestId") suspend fun deleteRequestMessages(requestId:String)
    @Query("SELECT * FROM messages WHERE id = :id") suspend fun message(id: String): MessageEntity?
    @Upsert suspend fun putMessage(value: MessageEntity)
    @Query("SELECT * FROM drafts") suspend fun allDrafts(): List<DraftEntity>
    @Query("SELECT * FROM messages") suspend fun allMessages(): List<MessageEntity>
    @Query("SELECT * FROM drafts WHERE conversationId = :id") fun observeDraft(id: String): Flow<DraftEntity?>
    @Query("SELECT * FROM drafts WHERE conversationId = :id") suspend fun draft(id: String): DraftEntity?
    @Upsert suspend fun putDraft(value: DraftEntity)
    @Query("SELECT * FROM runs WHERE requestId = :id") suspend fun run(id: String): RunEntity?
    @Query("SELECT * FROM runs WHERE requestId = :id") fun observeRun(id: String): Flow<RunEntity?>
    @Query("SELECT * FROM runs WHERE conversationId = :id ORDER BY updatedAt DESC") fun observeRuns(id: String): Flow<List<RunEntity>>
    @Query("SELECT * FROM runs ORDER BY updatedAt DESC") fun observeAllRuns(): Flow<List<RunEntity>>
    @Query("SELECT * FROM runs ORDER BY updatedAt DESC") suspend fun allRuns(): List<RunEntity>
    @Upsert suspend fun putRun(value: RunEntity)
    @Query("SELECT * FROM home_state WHERE `key` = :key") suspend fun state(key: String): HomeStateEntity?
    @Query("SELECT * FROM home_state WHERE `key` = :key") fun observeState(key: String): Flow<HomeStateEntity?>
    @Upsert suspend fun putState(value: HomeStateEntity)
    @Query("SELECT * FROM attachments WHERE id = :id") suspend fun attachment(id: String): AttachmentEntity?
    @Upsert suspend fun putAttachment(value: AttachmentEntity)
    @Query("SELECT * FROM session_mappings WHERE conversationId = :conversationId AND connectionId = :connectionId") suspend fun session(conversationId: String, connectionId: String): SessionEntity?
    @Upsert suspend fun putSession(value: SessionEntity)
    @Query("SELECT * FROM session_mappings WHERE connectionId=:connectionId") suspend fun sessions(connectionId:String):List<SessionEntity>
    @Query("DELETE FROM session_mappings WHERE conversationId = :conversationId") suspend fun deleteSessions(conversationId: String)
}

@Database(entities = [ConversationEntity::class, MessageEntity::class, DraftEntity::class, RunEntity::class, HomeStateEntity::class, AttachmentEntity::class, SessionEntity::class, HomeJournalEntity::class, HomeInboxEntity::class, HomeConflictEntity::class, HomeJournalControl::class, HistoryArchiveEntity::class], version = 3, exportSchema = true)
abstract class HomeDatabase : RoomDatabase() {
    abstract fun archives():HistoryArchiveDao
    abstract fun journal(): HomeJournalDao
    abstract fun dao(): HomeDao }
