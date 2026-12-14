package services

import (
	"context"
	"errors"
	"testing"
	"time"

	"github.com/generated/todo-list/internal/database"
	"github.com/generated/todo-list/internal/models"
)

func TestReopenGuard(t *testing.T) {
	ctx := context.Background()
	db, err := database.Connect(ctx, ":memory:")
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	done := time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC)
	todos := []models.Todo{
		{ID: 1, Title: "Read", Priority: "LOW", Tags: []string{}, Status: "DONE", CreatedAt: done, UpdatedAt: done, CompletedAt: &done},
		{ID: 2, Title: "Read", Priority: "LOW", Tags: []string{}, Status: "DONE", CreatedAt: done, UpdatedAt: done.Add(time.Second), CompletedAt: &done},
	}
	for _, model := range []any{&models.ServiceState{ID: 1, NextID: 3}, &todos} {
		if _, err := db.NewCreateTable().Model(model).Exec(ctx); err != nil {
			t.Fatal(err)
		}
		if _, err := db.NewInsert().Model(model).Exec(ctx); err != nil {
			t.Fatal(err)
		}
	}
	svc := NewTodoService(db, nil)
	if _, err := svc.Reopen(ctx, 99); !errors.Is(err, ErrNotFound) {
		t.Fatalf("expected missing key, got %v", err)
	}
	if _, err := svc.Reopen(ctx, 1); !errors.Is(err, ErrKernelPrecondition) {
		t.Fatalf("expected precondition failure, got %v", err)
	}
	if _, err := svc.Reopen(ctx, 2); err != nil {
		t.Fatal(err)
	}
	var rows []models.Todo
	if err := db.NewSelect().Model(&rows).Order("id").Scan(ctx); err != nil {
		t.Fatal(err)
	}
	if len(rows) != 2 || rows[0].Status != "DONE" || rows[0].CompletedAt == nil || !rows[0].CompletedAt.Equal(done) || rows[1].Status != "IN_PROGRESS" || rows[1].CompletedAt != nil {
		t.Fatalf("unexpected state: %+v", rows)
	}
}
