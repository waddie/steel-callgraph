;;; scopes.scm - shadowing fixture

(provide dispatch)

(struct thing (payload) #:transparent)

(define (dispatch thing other)
  ((thing-payload thing) other))

(define (looper start)
  (let loop ([i start])
    (if (zero? i) (finish i) (loop (- i 1)))))

(define (higher-order xs)
  (map transform xs))

(define (quoted)
  '(not-a-call other-thing))

(define (shadowed-by-lambda)
  (map (lambda (transform) (transform 1)) (list 1)))
