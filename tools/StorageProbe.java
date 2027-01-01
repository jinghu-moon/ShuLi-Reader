import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import android.os.Debug;
import java.io.File;
import java.io.RandomAccessFile;
import java.util.Arrays;
import java.util.Random;

/** Storage-only B/C comparison. Run via run_storage_probe.py in a disposable directory. */
public class StorageProbe {
    static final int BLOCK = 32768, COUNT = 1792;
    static final byte[] buf = new byte[BLOCK];
    static final char[] out = new char[BLOCK / 2];

    static long heap() {
        return Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
    }

    static String scalar(SQLiteDatabase db, String sql) {
        try (Cursor c = db.rawQuery(sql, null)) {
            if (!c.moveToFirst()) throw new AssertionError(sql);
            return c.getString(0);
        }
    }

    static int read(SQLiteDatabase db, RandomAccessFile file, int id) throws Exception {
        byte[] b = buf;
        if (file == null) {
            try (Cursor c = db.rawQuery("SELECT data FROM chunks WHERE id=?",
                    new String[]{Integer.toString(id)})) {
                if (!c.moveToFirst()) throw new AssertionError(id);
                b = c.getBlob(0);
            }
        } else {
            file.seek((long) id * BLOCK);
            file.readFully(b);
        }
        return consume(b,id);
    }

    static int consume(byte[] b, int id) {
        if (b.length != BLOCK) throw new AssertionError();
        for (int j=0; j<out.length; j++) out[j]=(char)((b[2*j]&255) | (b[2*j+1]<<8));
        return out[id % out.length];
    }

    static long bytes(File dir) {
        long size = 0;
        for (File f : dir.listFiles()) size += f.length();
        return size;
    }

    static SQLiteDatabase open(File path) {
        return SQLiteDatabase.openDatabase(path.getPath(), null,
                SQLiteDatabase.CREATE_IF_NECESSARY | SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING);
    }

    static void trial(File dir, boolean blob) throws Exception {
        File meta = new File(dir,"library.db");
        File body = new File(dir,"body");
        try (RandomAccessFile file = blob ? null : new RandomAccessFile(body, "rw");
             SQLiteDatabase db = open(meta)) {
            db.execSQL("CREATE TABLE revision(id INTEGER PRIMARY KEY, len INTEGER)");
            db.execSQL("CREATE TABLE chunks(id INTEGER PRIMARY KEY, data BLOB)");
            db.beginTransaction();
            try (SQLiteStatement insert = db.compileStatement("INSERT INTO chunks VALUES (?,?)")) {
                Random rng = new Random(42);
                for (int id=0; id<COUNT; id++) {
                    rng.nextBytes(buf);
                    if (blob) {
                        insert.bindLong(1,id);
                        insert.bindBlob(2,buf);
                        insert.executeInsert();
                    } else file.write(buf);
                }
                if (!blob) file.getFD().sync();
                db.execSQL("INSERT INTO revision VALUES (1,?)",new Object[]{BLOCK*COUNT});
                db.setTransactionSuccessful();
            } finally { db.endTransaction(); }
        }
        long start = System.nanoTime();
        try (SQLiteDatabase db = open(meta);
             RandomAccessFile file = blob ? null : new RandomAccessFile(body,"r")) {
            scalar(db,"SELECT len FROM revision WHERE id=1");
            int sum = read(db,file,0);
            long first = System.nanoTime()-start;
            long[] random = new long[512];
            Random rng = new Random(123);
            long peak = heap(), low = peak, nativeStart = Debug.getNativeHeapAllocatedSize(), nativePeak = nativeStart;
            for (int i=0; i<random.length; i++) {
                int id = rng.nextInt(COUNT);
                start=System.nanoTime();
                sum+=read(db,file,id);
                random[i]=System.nanoTime()-start;
                peak=Math.max(peak,heap());
                nativePeak=Math.max(nativePeak,Debug.getNativeHeapAllocatedSize());
            }
            Arrays.sort(random);
            start=System.nanoTime();
            for (int id=0; id<COUNT; id++) sum+=read(db,file,id);
            long scan=System.nanoTime()-start;
            int batched = 0;
            start = System.nanoTime();
            if (blob) {
                // Sequential work can amortize query setup. Bound each batch at 256 KiB.
                for (int id=0; id<COUNT; id+=8) {
                    try (Cursor c=db.rawQuery("SELECT id,data FROM chunks WHERE id>=? ORDER BY id LIMIT 8",
                            new String[]{Integer.toString(id)})) {
                        while (c.moveToNext()) batched+=consume(c.getBlob(1),c.getInt(0));
                    }
                }
            } else {
                file.seek(0);
                for (int id=0; id<COUNT; id++) {
                    file.readFully(buf);
                    batched+=consume(buf,id);
                }
            }
            long sequential=System.nanoTime()-start;
            String mode=scalar(db,"PRAGMA journal_mode");
            if (!"0".equals(scalar(db,"PRAGMA wal_checkpoint(TRUNCATE)"))) throw new AssertionError();
            long size=bytes(dir);
            db.beginTransaction();
            try {
                if (blob) db.execSQL("INSERT INTO chunks VALUES (1800,x'704e')");
                else {
                    try (RandomAccessFile delta = new RandomAccessFile(new File(dir,"delta"),"rw")) {
                        delta.write(new byte[]{0x70,0x4e});
                        delta.getFD().sync();
                    }
                }
                db.execSQL("INSERT INTO revision VALUES (2,?)",new Object[]{BLOCK*COUNT+2});
                db.setTransactionSuccessful();
            } finally { db.endTransaction(); }
            System.out.println((blob?"C":"B")+" "+mode+" openFirst_us="+first/1000+
                    " randomP50_us="+random[255]/1000+" randomP95_us="+random[486]/1000+
                    " scan_ms="+scan/1000000+" sequential_ms="+sequential/1000000+" javaSwing_KiB="+(peak-low)/1024+
                    " nativeSwing_KiB="+(nativePeak-nativeStart)/1024+" size="+size+
                    " editGrowth="+(bytes(dir)-size)+" check="+sum+" seqCheck="+batched);
        }
    }

    public static void main(String[] args) throws Exception {
        File dir=new File(args[0],"trial");
        for (int i=0; i<12; i++) {
            if (!dir.mkdir()) throw new AssertionError();
            try { trial(dir, i%4==1 || i%4==2); }
            finally {
                File[] files=dir.listFiles();
                if (files!=null) for (File file:files) if (!file.delete()) throw new AssertionError();
                if (!dir.delete()) throw new AssertionError();
            }
        }
    }
}
