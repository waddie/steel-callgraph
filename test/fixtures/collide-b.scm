;;; collide-b.scm - defines its own drop-prefix while also requiring collide-a

(provide local-user)

(require "collide-a.scm")

(define (drop-prefix s p) s)

(define (local-user s)
  (drop-prefix s "x"))
