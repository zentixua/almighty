cmd("op Thief", "tp Thief 18 -60 5"); console("op Thief"); time.sleep(1)
show("rollback", tail(lambda: console(f"execute as Thief at @s run co rollback area 20 {secs()}s")))
time.sleep(5); world("rolled back", "before")
