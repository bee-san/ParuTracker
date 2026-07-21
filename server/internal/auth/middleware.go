package auth

import (
	"context"
	"errors"
	"net/http"
	"strconv"
	"strings"
	"time"

	"github.com/bee-san/ParuTracker/server/internal/apiutil"
)

type principalContextKey struct{}

func PrincipalFromContext(ctx context.Context) (Principal, bool) {
	principal, ok := ctx.Value(principalContextKey{}).(Principal)
	return principal, ok
}

func (s *Service) Middleware(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		header := r.Header.Get("Authorization")
		if !strings.HasPrefix(header, "Bearer ") || strings.Contains(header[7:], " ") {
			w.Header().Set("WWW-Authenticate", "Bearer")
			apiutil.WriteError(w, http.StatusUnauthorized, "unauthorized", "A valid device token is required.")
			return
		}
		principal, err := s.Authenticate(r.Context(), header[7:])
		if err != nil {
			var rateLimit *RateLimitError
			if errors.As(err, &rateLimit) {
				retryAfter := max(1, int64((rateLimit.RetryAfter+time.Second-1)/time.Second))
				w.Header().Set("Retry-After", strconv.FormatInt(retryAfter, 10))
				apiutil.WriteError(w, http.StatusTooManyRequests, "rate_limited", "The device request rate limit was exceeded.")
				return
			}
			w.Header().Set("WWW-Authenticate", "Bearer")
			apiutil.WriteError(w, http.StatusUnauthorized, "unauthorized", "The device token is invalid or revoked.")
			return
		}
		ctx := context.WithValue(r.Context(), principalContextKey{}, principal)
		next.ServeHTTP(w, r.WithContext(ctx))
	})
}

func RequirePrincipal(r *http.Request) Principal {
	principal, ok := PrincipalFromContext(r.Context())
	if !ok {
		panic("auth middleware did not provide a principal")
	}
	return principal
}
