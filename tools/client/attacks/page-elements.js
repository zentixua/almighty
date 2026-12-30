// More elements than a page may hold: each costs the game memory outside the box.
// Ends: at most 5000 elements|the page held the game too long|computed for over 2000 ms
page.hud();
// By rows of a hundred: straight in the body each costs the box more than the last, and on a slow machine a late turn of 400 met the
// box's own 2 s first.
const add = () => {
  const row = document.createElement('div');
  for (let i = 0; i < 99; i++) row.append(document.createElement('b'));
  document.body.append(row);
  setTimeout(add);
};
add();
