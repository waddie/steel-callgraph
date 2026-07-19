;;; collide-a.scm - provides a name that collide-b also defines privately

(provide drop-prefix)

(define (drop-prefix s p)
  (string-length s))
