package cn.meijia.buildcare;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public final class TodoController {
    private final AuthService auth;
    private final TodoService todos;
    public TodoController(AuthService auth, TodoService todos) { this.auth = auth; this.todos = todos; }
    @GetMapping("/api/v1/todos")
    public PersonnelService.Page<TodoService.Todo> list(@RequestParam(defaultValue="PENDING") String status,
            @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="20") int pageSize, HttpServletRequest request) {
        return todos.list(auth.resolve(request, true), status, page, pageSize);
    }
}
