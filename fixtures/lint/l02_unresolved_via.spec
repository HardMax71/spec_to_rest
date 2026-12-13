service Tasks {
  enum Status { TODO, IN_PROGRESS }
  entity Todo {
    id: Int
    status: Status
  }
  state { todos: Int -> lone Todo }
  transition TodoLifecycle {
    entity: Todo
    field: status
    IN_PROGRESS -> TODO via PauseWork
  }
  operation GetTodo {
    input: id: Int
    output: todo: Todo
    requires: id in todos
    ensures: todo = todos[id]
  }
}
