# Its commands need a player: run as the bot, opped, standing on the spot.
console("op Thief"); cmd("tp Thief 18 -60 5"); time.sleep(1)
show("lookup", tail(lambda: console(f"execute as Thief at @s run ag lookup radius 20 {secs()}s")))
show("rollback", tail(lambda: console(f"execute as Thief at @s run ag rollback radius 20 {secs()}s")))
time.sleep(5); world("rolled back", "before")
