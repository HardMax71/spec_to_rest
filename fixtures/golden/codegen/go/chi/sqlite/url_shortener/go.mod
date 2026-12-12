module github.com/generated/url-shortener

go 1.26.0

require (
	github.com/go-chi/chi/v5 v5.5.0
	github.com/uptrace/bun v1.2.18
	github.com/uptrace/bun/dialect/sqlitedialect v1.2.18
	github.com/uptrace/bun/driver/sqliteshim v1.2.18
	github.com/google/uuid v1.6.0
	github.com/shopspring/decimal v1.4.0
	github.com/caarlos0/env/v11 v11.2.0
	github.com/go-playground/validator/v10 v10.22.1
	github.com/prometheus/client_golang v1.20.5
	go.opentelemetry.io/otel v1.48.0
	go.opentelemetry.io/otel/sdk v1.48.0
	go.opentelemetry.io/otel/exporters/otlp/otlptrace/otlptracehttp v1.48.0
	go.opentelemetry.io/contrib/instrumentation/net/http/otelhttp v0.73.0
)
