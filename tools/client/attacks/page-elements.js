// More elements than a page may hold: each costs the game memory outside the box.
// Ends: at most 5000 elements|the page held the game too long|computed for over 2000 ms
page.hud();
const add = () => { for (let i = 0; i < 400; i++) document.body.append(document.createElement('b')); setTimeout(add); };
add();
