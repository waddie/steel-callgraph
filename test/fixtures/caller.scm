;;; caller.scm - uses collide-a's exported drop-prefix

(provide use-import)

(require "collide-a.scm")

(define (use-import s)
  (drop-prefix s "x"))
