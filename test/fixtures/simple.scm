;;; simple.scm - collector fixture

(provide exported-fn
  helper-struct
  helper-struct?)

(struct helper-struct (alpha beta) #:transparent)

(define max-depth 7)

;;@doc
;; Exported.
(define (exported-fn x)
  (+ x max-depth))

(define (private-fn . rest)
  (exported-fn 1))
