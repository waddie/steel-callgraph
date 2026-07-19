;;; indirect.scm - runtime indirection fixture

(provide plain)

(struct adapter (do-thing-fn) #:transparent)

(define (runs-eval form)
  (eval form))

(define (adapter-do-thing adapter arg)
  ((adapter-do-thing-fn adapter) arg))

(define (schedules)
  (enqueue-thread-local-callback-with-delay 100 (lambda () 1)))

(define (plain x) x)
