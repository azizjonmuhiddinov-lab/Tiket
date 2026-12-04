package uz.konduktir

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

data class Student(
    val id: Long, val fio: String, val sinf: String,
    val kartaNomi: String, val kartaUid: String?, val balans: Long,
    val qarzSana: Long?   // qarz boshlangan vaqt (balans minusga tushgan payt)
)

data class TapLog(val vaqt: Long, val fio: String, val sinf: String, val kartaUid: String, val summa: Long)

class Db(ctx: Context) : SQLiteOpenHelper(ctx, "konduktir.db", null, 2) {

    override fun onCreate(d: SQLiteDatabase) {
        d.execSQL(
            "CREATE TABLE student(id INTEGER PRIMARY KEY AUTOINCREMENT, fio TEXT NOT NULL, " +
                "sinf TEXT NOT NULL, karta_nomi TEXT NOT NULL DEFAULT '', karta_uid TEXT UNIQUE, " +
                "balans INTEGER NOT NULL DEFAULT 0, qarz_sana INTEGER)"
        )
        d.execSQL(
            "CREATE TABLE tap(id INTEGER PRIMARY KEY AUTOINCREMENT, student_id INTEGER NOT NULL, " +
                "vaqt INTEGER NOT NULL, fio TEXT NOT NULL, sinf TEXT NOT NULL, " +
                "karta_uid TEXT NOT NULL, summa INTEGER NOT NULL)"
        )
    }

    override fun onUpgrade(d: SQLiteDatabase, o: Int, n: Int) {
        if (o < 2) {
            d.execSQL("ALTER TABLE student ADD COLUMN qarz_sana INTEGER")
            // eski qarzdorlar uchun: oxirgi o'tish vaqtini taxminiy qarz sanasi qilamiz
            d.execSQL(
                "UPDATE student SET qarz_sana=(SELECT MAX(vaqt) FROM tap WHERE student_id=student.id) WHERE balans<0"
            )
        }
    }

    private val cols = "id,fio,sinf,karta_nomi,karta_uid,balans,qarz_sana"

    private fun toStudent(c: Cursor) =
        Student(
            c.getLong(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4), c.getLong(5),
            if (c.isNull(6)) null else c.getLong(6)
        )

    fun students(): List<Student> =
        readableDatabase.rawQuery("SELECT $cols FROM student ORDER BY sinf, fio", null).use { c ->
            buildList { while (c.moveToNext()) add(toStudent(c)) }
        }

    fun debtors(): List<Student> = students().filter { it.balans < 0 }.sortedBy { it.balans }

    fun byUid(uid: String): Student? =
        readableDatabase.rawQuery("SELECT $cols FROM student WHERE karta_uid=?", arrayOf(uid)).use { c ->
            if (c.moveToFirst()) toStudent(c) else null
        }

    /** false — bu karta boshqa o'quvchiga biriktirilgan */
    fun addStudent(fio: String, sinf: String, uid: String): Boolean {
        val v = ContentValues().apply {
            put("fio", fio); put("sinf", sinf); put("karta_nomi", ""); put("karta_uid", uid)
        }
        return writableDatabase.insert("student", null, v) != -1L
    }

    fun deleteStudent(id: Long) {
        writableDatabase.delete("student", "id=?", arrayOf(id.toString()))
    }

    /** false — bu karta boshqa o'quvchiga biriktirilgan */
    fun bindCard(id: Long, uid: String): Boolean = try {
        val v = ContentValues().apply { put("karta_uid", uid) }
        writableDatabase.update("student", v, "id=?", arrayOf(id.toString()))
        true
    } catch (e: SQLiteConstraintException) {
        false
    }

    /** Balans o'zgargandan keyin qarz sanasini to'g'rilaydi */
    private fun fixDebt(id: Long) {
        writableDatabase.execSQL(
            "UPDATE student SET qarz_sana=CASE WHEN balans<0 THEN COALESCE(qarz_sana, ?) ELSE NULL END WHERE id=?",
            arrayOf<Any>(System.currentTimeMillis(), id)
        )
    }

    fun addBalance(id: Long, delta: Long) {
        writableDatabase.execSQL("UPDATE student SET balans=balans+? WHERE id=?", arrayOf<Any>(delta, id))
        fixDebt(id)
    }

    fun setBalance(id: Long, value: Long) {
        writableDatabase.execSQL("UPDATE student SET balans=? WHERE id=?", arrayOf<Any>(value, id))
        fixDebt(id)
    }

    fun lastTap(studentId: Long): Long? =
        readableDatabase.rawQuery("SELECT MAX(vaqt) FROM tap WHERE student_id=?", arrayOf(studentId.toString()))
            .use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null }

    /** Pulni yechadi (balans minusga tushishi mumkin), yangi balansni qaytaradi */
    fun charge(s: Student, uid: String, now: Long, fare: Long): Long {
        val d = writableDatabase
        d.beginTransaction()
        try {
            d.execSQL(
                "UPDATE student SET balans=balans-?, " +
                    "qarz_sana=CASE WHEN balans>=0 AND balans-?<0 THEN ? ELSE qarz_sana END WHERE id=?",
                arrayOf<Any>(fare, fare, now, s.id)
            )
            val v = ContentValues().apply {
                put("student_id", s.id); put("vaqt", now); put("fio", s.fio)
                put("sinf", s.sinf); put("karta_uid", uid); put("summa", fare)
            }
            d.insert("tap", null, v)
            d.setTransactionSuccessful()
        } finally {
            d.endTransaction()
        }
        return s.balans - fare
    }

    fun taps(): List<TapLog> =
        readableDatabase.rawQuery(
            "SELECT vaqt,fio,sinf,karta_uid,summa FROM tap ORDER BY vaqt DESC", null
        ).use { c ->
            buildList { while (c.moveToNext()) add(TapLog(c.getLong(0), c.getString(1), c.getString(2), c.getString(3), c.getLong(4))) }
        }
}
