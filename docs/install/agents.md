# Install Almighty for your user

English · [Русский](../ru/install/agents.md)

For an AI agent with a terminal whose user asked for Almighty, an AI game master for Minecraft. One command installs it,
and arguments answer every question, so it never waits for a person.

## Before you run it

1. **Find the server's folder:** the one with `server.properties` and `mods/`. For single player there is none.
2. **Ask your user how to pay:** their Claude subscription or a Claude API key. Nothing else tells you. For a server
   open to anyone recommend the key, since a subscription is meant for personal use.
3. **Ask them to stop the server** if it is running, and to start it afterwards, or do both if they let you.

Do not read, print or store their key or sign-in yourself.

## Run it

TODO-RUN

## Arguments

TODO-ARGS

## Check the result

Start the server. Its console says that the game master is connected, and `/almighty minds` in the console says
`host connected`. Then ask your user to write `/gm hello` in the game: installed means that the game master answers.

Tell your user who owns the server, how they pay, and with a key the spending cap.

See also: [Installation](README.md) · [GM host settings](../reference/gm-host.md) ·
[Troubleshooting](../help/troubleshooting.md)
