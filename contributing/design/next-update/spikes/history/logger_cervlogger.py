show("lookup", tail(lambda: console(P + f"cl lookup t:{secs()}s r:20")))
show("rollback blocks", tail(lambda: console(P + f"cl rollback t:{secs()}s r:20")))
show("rollback containers", tail(lambda: console(P + f"cl rollback t:{secs()}s r:20 a:container")))
time.sleep(5); world("rolled back", "before")
show("restore", tail(lambda: console(P + f"cl restore t:{secs()}s r:20"))); show("restore containers", tail(lambda: console(P + f"cl restore t:{secs()}s r:20 a:container"))); time.sleep(3); world("restored", "damaged")
import sqlite3, glob as gl
for f in gl.glob(d + "/config/cervlogger/*.db") + gl.glob(d + "/world/**/*cerv*.db", recursive=True):
    db = sqlite3.connect(f"file:{f}?mode=ro", uri=True)
    for n, sql in db.execute("select name, sql from sqlite_master where type='table' and name in ('co_block','co_container')"): show(n, [sql] + [str(x)[:300] for x in db.execute(f"select * from {n} order by 1 desc limit 5")])
