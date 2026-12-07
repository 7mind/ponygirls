// A pane's reading that stands still and never reads: for the tests of the pane's bound and of a reading that is
// given up. Its process is ended by whoever asked, or ends itself a second after the bound it was told.
Atomics.wait(new Int32Array(new SharedArrayBuffer(4)), 0, 0);
