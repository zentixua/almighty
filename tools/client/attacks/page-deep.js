// Elements one inside another by hundreds, under the player's pointer.
// Ends: elements nest at most|the page held the game too long|could not be shown: java.lang.StackOverflowError
page.window();
let at = document.body;
for (let i = 0; i < 400; i++) { const e = document.createElement('div'); at.append(e); at = e; }
