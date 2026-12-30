// Says: "refused"
// Stays
// The engine's own way out, named directly: it has no name for a program.
const names = ['java_invoke', 'Javy', 'quickjs4j_engine', '__box', 'require', 'process', 'fetch'].filter((n) => n in globalThis);
emit(names.length ? names : 'refused');
