;;; requires.scm - require-form fixture

(provide nothing)

(require "sibling.scm")
(require (only-in "other.scm" alpha beta))
(require (prefix-in helix. "helix/commands.scm"))
(require "steel/result")
(require-builtin helix/components)
(#%require-dylib "libsteel_nrepl"
  (prefix-in ffi. (only-in connect close)))

(define (nothing) 1)
