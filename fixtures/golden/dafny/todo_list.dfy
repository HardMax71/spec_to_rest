// AUTO-GENERATED Dafny skeleton for service TodoList.
// Spec-derived signatures and contracts are immutable; only method bodies are synthesized.

datatype Option<T> = None | Some(value: T)

ghost function TheBy<K, V>(m: map<K, V>, p: K -> bool): K
  requires exists k :: k in m && p(k)
  requires forall k1, k2 :: k1 in m && k2 in m && p(k1) && p(k2) ==> k1 == k2
  ensures TheBy(m, p) in m && p(TheBy(m, p))
{
  var k :| k in m && p(k); k
}

ghost function TheBySet<T>(s: set<T>, p: T -> bool): T
  requires exists x :: x in s && p(x)
  requires forall x1, x2 :: x1 in s && x2 in s && p(x1) && p(x2) ==> x1 == x2
  ensures TheBySet(s, p) in s && p(TheBySet(s, p))
{
  var x :| x in s && p(x); x
}

datatype Status = TODO | IN_PROGRESS | DONE | ARCHIVED
datatype Priority = LOW | MEDIUM | HIGH | URGENT

datatype Todo = Todo(id: int, title: string, description: Option<string>, status: Status, priority: Priority, created_at: int, updated_at: int, completed_at: Option<int>, tags: set<string>)

predicate TodoInv(x: Todo)
{
  (x.id > 0)
  && ((|x.title| >= 1 && |x.title| <= 200))
  && ((x.status == DONE ==> x.completed_at != None))
  && ((x.status != DONE ==> x.completed_at == None))
  && (x.updated_at >= x.created_at)
}

class ServiceState
{
  var todos: map<int, Todo>
  var next_id: int
}

predicate ServiceStateInv(st: ServiceState)
  reads st
{
  (forall id :: (id in st.todos) ==> (id > 0))
  && (st.next_id > 0)
  && (forall id :: (id in st.todos) ==> (id < st.next_id))
  && (forall id :: (id in st.todos) ==> ((st.todos[id].status == DONE <==> st.todos[id].completed_at != None)))
  && (forall k :: k in st.todos ==> TodoInv(st.todos[k]))
}

function {:extern "vowfox_externs", "now"} now(): int

predicate RequiresCreateTodo(st: ServiceState, title: string, description: Option<string>, priority: Priority, tags: set<string>)
  reads st
{
  (ServiceStateInv(st))
  && (|title| >= 1)
  && (|title| <= 200)
}
method CreateTodo(st: ServiceState, title: string, description: Option<string>, priority: Priority, tags: set<string>) returns (todo: Todo)
  modifies st
  requires ServiceStateInv(st)
  requires |title| >= 1
  requires |title| <= 200
  ensures todo.id == old(st.next_id)
  ensures todo.title == title
  ensures todo.description == description
  ensures todo.status == TODO
  ensures todo.priority == priority
  ensures todo.tags == tags
  ensures todo.completed_at == None
  ensures st.next_id == old(st.next_id) + 1
  ensures st.todos == old(st.todos)[todo.id := todo]
  ensures |st.todos| == |old(st.todos)| + 1
  ensures ServiceStateInv(st)
{
  // YOUR CODE HERE
}

predicate HasKeysGetTodo(st: ServiceState, id: int)
  reads st
{
  id in st.todos
}
predicate RequiresGetTodo(st: ServiceState, id: int)
  reads st
{
  (ServiceStateInv(st))
  && (id in st.todos)
}
method GetTodo(st: ServiceState, id: int) returns (todo: Todo)
  modifies st
  requires ServiceStateInv(st)
  requires id in st.todos
  ensures (id in old(st.todos) && todo == old(st.todos)[id])
  ensures st.todos == old(st.todos)
  ensures ServiceStateInv(st)
{
  // YOUR CODE HERE
}

predicate RequiresListTodos(st: ServiceState, status_filter: Option<Status>, priority_filter: Option<Priority>, tag_filter: Option<string>)
  reads st
{
  (ServiceStateInv(st))
}
method ListTodos(st: ServiceState, status_filter: Option<Status>, priority_filter: Option<Priority>, tag_filter: Option<string>) returns (results: seq<Todo>)
  modifies st
  requires ServiceStateInv(st)
  ensures forall t :: (t in results) ==> ((((t in old(st.todos).Values && (status_filter == None || t.status == status_filter.value)) && (priority_filter == None || t.priority == priority_filter.value)) && (tag_filter == None || tag_filter.value in t.tags)))
  ensures st.todos == old(st.todos)
  ensures ServiceStateInv(st)
{
  // YOUR CODE HERE
}

predicate HasKeysUpdateTodo(st: ServiceState, id: int, title: Option<string>, description: Option<string>, priority: Option<Priority>, tags: Option<set<string>>)
  reads st
{
  id in st.todos
}
predicate RequiresUpdateTodo(st: ServiceState, id: int, title: Option<string>, description: Option<string>, priority: Option<Priority>, tags: Option<set<string>>)
  reads st
{
  (ServiceStateInv(st))
  && (id in st.todos)
  && ((title != None ==> (|title.value| >= 1 && |title.value| <= 200)))
}
method UpdateTodo(st: ServiceState, id: int, title: Option<string>, description: Option<string>, priority: Option<Priority>, tags: Option<set<string>>) returns (todo: Todo)
  modifies st
  requires ServiceStateInv(st)
  requires id in st.todos
  requires (title != None ==> (|title.value| >= 1 && |title.value| <= 200))
  ensures todo.id == id
  ensures (title != None ==> todo.title == title.value)
  ensures (description != None ==> todo.description == description)
  ensures (priority != None ==> todo.priority == priority.value)
  ensures (tags != None ==> todo.tags == tags.value)
  ensures (title == None ==> todo.title == old(st.todos)[id].title)
  ensures (id in old(st.todos) && todo.status == old(st.todos)[id].status)
  ensures (id in old(st.todos) && todo.updated_at >= old(st.todos)[id].updated_at)
  ensures st.todos == old(st.todos)[id := todo]
  ensures ServiceStateInv(st)
{
  // YOUR CODE HERE
}

predicate HasKeysStartWork(st: ServiceState, id: int)
  reads st
{
  id in st.todos
}
predicate RequiresStartWork(st: ServiceState, id: int)
  reads st
{
  (ServiceStateInv(st))
  && (id in st.todos)
  && (st.todos[id].status == TODO)
}
method StartWork(st: ServiceState, id: int) returns (todo: Todo)
  modifies st
  requires ServiceStateInv(st)
  requires id in st.todos
  requires st.todos[id].status == TODO
  ensures (id in old(st.todos) && todo == old(st.todos)[id].(status := IN_PROGRESS))
  ensures st.todos == old(st.todos)[id := todo]
  ensures id in st.todos
  ensures (id in st.todos && st.todos[id].status == IN_PROGRESS)
  ensures ServiceStateInv(st)
{
  // YOUR CODE HERE
}

predicate HasKeysComplete(st: ServiceState, id: int)
  reads st
{
  id in st.todos
}
predicate RequiresComplete(st: ServiceState, id: int)
  reads st
{
  (ServiceStateInv(st))
  && (id in st.todos)
  && (st.todos[id].status == IN_PROGRESS)
}
method Complete(st: ServiceState, id: int) returns (todo: Todo)
  modifies st
  requires ServiceStateInv(st)
  requires id in st.todos
  requires st.todos[id].status == IN_PROGRESS
  ensures (id in old(st.todos) && todo == old(st.todos)[id].(status := DONE, completed_at := Some(now())))
  ensures st.todos == old(st.todos)[id := todo]
  ensures id in st.todos
  ensures (id in st.todos && st.todos[id].status == DONE)
  ensures ServiceStateInv(st)
{
  // YOUR CODE HERE
}

predicate HasKeysReopen(st: ServiceState, id: int)
  reads st
{
  id in st.todos
}
predicate RequiresReopen(st: ServiceState, id: int)
  reads st
{
  (ServiceStateInv(st))
  && (id in st.todos)
  && (st.todos[id].status == DONE)
  && (st.todos[id].completed_at != None)
  && (st.todos[id].updated_at > st.todos[id].completed_at.value)
}
method Reopen(st: ServiceState, id: int) returns (todo: Todo)
  modifies st
  requires ServiceStateInv(st)
  requires id in st.todos
  requires st.todos[id].status == DONE
  requires st.todos[id].completed_at != None
  requires st.todos[id].updated_at > st.todos[id].completed_at.value
  ensures (id in old(st.todos) && todo == old(st.todos)[id].(completed_at := None, status := IN_PROGRESS))
  ensures st.todos == old(st.todos)[id := todo]
  ensures id in st.todos
  ensures (id in st.todos && st.todos[id].status == IN_PROGRESS)
  ensures ServiceStateInv(st)
{
  // YOUR CODE HERE
}

predicate HasKeysArchive(st: ServiceState, id: int)
  reads st
{
  id in st.todos
}
predicate RequiresArchive(st: ServiceState, id: int)
  reads st
{
  (ServiceStateInv(st))
  && (id in st.todos)
  && (st.todos[id].status in {TODO, DONE})
}
method Archive(st: ServiceState, id: int)
  modifies st
  requires ServiceStateInv(st)
  requires id in st.todos
  requires st.todos[id].status in {TODO, DONE}
  ensures (id in st.todos && st.todos[id].status == ARCHIVED)
  ensures |st.todos| == |old(st.todos)|
  ensures id in st.todos
  ensures ServiceStateInv(st)
{
  // YOUR CODE HERE
}

predicate HasKeysDeleteTodo(st: ServiceState, id: int)
  reads st
{
  id in st.todos
}
predicate RequiresDeleteTodo(st: ServiceState, id: int)
  reads st
{
  (ServiceStateInv(st))
  && (id in st.todos)
}
method DeleteTodo(st: ServiceState, id: int)
  modifies st
  requires ServiceStateInv(st)
  requires id in st.todos
  ensures id !in st.todos
  ensures |st.todos| == |old(st.todos)| - 1
  ensures ServiceStateInv(st)
{
  // YOUR CODE HERE
}
