// Ends: nested too deep
// A value that would end the thread that reads it by recursion.
let a = [];
for (let i = 0; i < 500; i++) a = [a];
emit(a);
