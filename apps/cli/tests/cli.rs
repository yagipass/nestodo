use std::process::{Command, Output};

use mockito::{Matcher, Mock, Server, ServerGuard};
use serde_json::{Value, json};

fn server() -> ServerGuard {
    let mut server = Server::new();
    server
        .mock("HEAD", "/")
        .match_header("cf-access-metadata-request", "true")
        .with_status(200)
        .create();
    server
}

fn nestodo(server: &ServerGuard, args: &[&str]) -> Output {
    Command::new(env!("CARGO_BIN_EXE_nestodo"))
        .args(args)
        .env("NESTODO_BASE_URL", server.url())
        .env("NO_COLOR", "1")
        .env("TZ", "JST-9")
        .output()
        .unwrap()
}

fn stdout(output: &Output) -> String {
    String::from_utf8_lossy(&output.stdout).into_owned()
}

fn stderr(output: &Output) -> String {
    String::from_utf8_lossy(&output.stderr).into_owned()
}

fn api(server: &mut ServerGuard, method: &str, path: impl Into<Matcher>) -> Mock {
    server
        .mock(method, path)
        .match_header("origin", Matcher::Missing)
        .with_header("content-type", "application/json")
}

fn untouched(server: &mut ServerGuard, method: &str) -> Mock {
    server.mock(method, Matcher::Any).expect(0).create()
}

fn nestodo_sending_nothing(args: &[&str]) -> Output {
    let mut server = Server::new();
    let mocks = ["HEAD", "GET", "POST", "PATCH"].map(|method| untouched(&mut server, method));
    let output = nestodo(&server, args);
    for mock in mocks {
        mock.assert();
    }
    output
}

fn item(id: u64, parent: Option<u64>, position: usize, title: &str, done: bool) -> Value {
    json!({
        "id": id,
        "parentId": parent,
        "position": position,
        "title": title,
        "completedAt": done.then_some("2026-10-20 09:00:00"),
        "collapsed": false,
    })
}

fn with_icon(mut item: Value, icon: &str) -> Value {
    item["icon"] = json!(icon);
    item
}

fn stored(id: u64, parent: Option<u64>, position: usize, title: &str, done: bool) -> String {
    json!({ "todo": item(id, parent, position, title, done) }).to_string()
}

fn listing(server: &mut ServerGuard, todos: Value) -> Mock {
    api(server, "GET", "/api/v1/todos")
        .with_body(json!({ "todos": todos }).to_string())
        .create()
}

fn outline(server: &mut ServerGuard) -> Mock {
    listing(
        server,
        json!([
            item(1, None, 0, "Work", false),
            item(4, Some(1), 0, "v2 release", false),
            item(7, Some(4), 0, "Show the CLI list as a tree", false),
            item(8, Some(4), 1, "Check the Android IME toolbar", false),
            item(9, Some(4), 2, "Build the web outline screen", false),
            item(10, Some(4), 3, "Draft the release notes", true),
            item(5, Some(1), 1, "Prepare for the 1on1", false),
            item(2, None, 1, "Chores", false),
            item(18, None, 2, "Book the dentist", false),
        ]),
    )
}

fn patch(server: &mut ServerGuard, id: u64, body: Value, response: String) -> Mock {
    api(server, "PATCH", format!("/api/v1/todos/{id}").as_str())
        .match_body(Matcher::Json(body))
        .with_body(response)
        .create()
}

#[test]
fn lists_the_whole_outline_as_a_tree_with_the_ids_other_commands_take() {
    let mut server = server();
    outline(&mut server);

    let output = nestodo(&server, &["list"]);

    assert!(output.status.success(), "{}", stderr(&output));
    assert_eq!(
        stdout(&output),
        "Home\n \
         1 [ ] ├── Work  0/2\n \
         4 [ ] │   ├── v2 release  1/4\n \
         7 [ ] │   │   ├── Show the CLI list as a tree\n \
         8 [ ] │   │   ├── Check the Android IME toolbar\n \
         9 [ ] │   │   ├── Build the web outline screen\n\
         10 [x] │   │   └── Draft the release notes\n \
         5 [ ] │   └── Prepare for the 1on1\n \
         2 [ ] ├── Chores\n\
         18 [ ] └── Book the dentist\n"
    );
}

#[test]
fn points_to_todo_list_when_an_id_does_not_exist() {
    let mut server = server();
    outline(&mut server);

    let output = nestodo(&server, &["show", "42"]);

    assert_eq!(output.status.code(), Some(1));
    assert!(
        stderr(&output).contains("todo 42 not found, so run `nestodo list`"),
        "{}",
        stderr(&output)
    );
}

#[test]
fn adds_at_the_end_of_home_without_an_origin_header_or_an_extra_request() {
    let mut server = server();
    let list = untouched(&mut server, "GET");
    let create = api(&mut server, "POST", "/api/v1/todos")
        .match_body(Matcher::Json(json!({ "title": "Buy an umbrella" })))
        .with_status(201)
        .with_body(stored(19, None, 3, "Buy an umbrella", false))
        .create();

    let output = nestodo(&server, &["add", "Buy an umbrella"]);

    assert!(output.status.success(), "{}", stderr(&output));
    create.assert();
    list.assert();
    assert_eq!(stdout(&output), "19 [ ] Buy an umbrella\n  under Home\n");
}

#[test]
fn trims_the_title_because_the_server_does_not_trim_titles() {
    let mut server = server();
    outline(&mut server);
    let create = api(&mut server, "POST", "/api/v1/todos")
        .match_body(Matcher::Json(json!({ "title": "Buy an umbrella" })))
        .with_status(201)
        .with_body(stored(19, None, 3, "Buy an umbrella", false))
        .create();
    let edit = patch(
        &mut server,
        5,
        json!({ "title": "Buy an umbrella" }),
        stored(5, Some(1), 1, "Buy an umbrella", false),
    );

    for args in [
        &["add", "  Buy an umbrella\n"][..],
        &["edit", "5", "--title", "  Buy an umbrella\n"],
    ] {
        let output = nestodo(&server, args);
        assert!(output.status.success(), "{}", stderr(&output));
    }
    create.assert();
    edit.assert();
}

#[test]
fn adds_under_a_parent_and_says_where_it_landed() {
    let mut server = server();
    outline(&mut server);
    let create = api(&mut server, "POST", "/api/v1/todos")
        .match_body(Matcher::Json(
            json!({ "title": "API reference", "parentId": 7 }),
        ))
        .with_status(201)
        .with_body(stored(19, Some(7), 0, "API reference", false))
        .create();

    let output = nestodo(&server, &["add", "API reference", "-p", "7"]);

    assert!(output.status.success(), "{}", stderr(&output));
    create.assert();
    assert_eq!(
        stdout(&output),
        "19 [ ] API reference\n  under Home › Work › v2 release › Show the CLI list as a tree\n"
    );
}

#[test]
fn adds_right_after_a_todo_by_asking_for_the_slot_behind_it_under_its_parent() {
    let mut server = server();
    outline(&mut server);
    let create = api(&mut server, "POST", "/api/v1/todos")
        .match_body(Matcher::Json(
            json!({ "title": "Write the release announcement", "parentId": 4, "index": 3 }),
        ))
        .with_status(201)
        .with_body(stored(
            19,
            Some(4),
            3,
            "Write the release announcement",
            false,
        ))
        .create();

    let output = nestodo(
        &server,
        &["add", "Write the release announcement", "--after", "9"],
    );

    assert!(output.status.success(), "{}", stderr(&output));
    create.assert();
}

#[test]
fn rejects_a_blank_title_itself_because_the_server_now_accepts_blank_outline_rows() {
    for args in [&["add", "   "][..], &["edit", "5", "--title", ""]] {
        let output = nestodo_sending_nothing(args);
        assert_eq!(output.status.code(), Some(1), "{args:?}");
        assert_eq!(stderr(&output), "error: Enter a title\n", "{args:?}");
    }
}

#[test]
fn shows_the_servers_validation_message() {
    let mut server = server();
    api(&mut server, "POST", "/api/v1/todos")
        .with_status(400)
        .with_body(
            r#"{"error":"Validation failed","issues":[{"slot":"body","issues":[{"message":"Title must be 2000 characters or fewer","path":"title"}]}]}"#,
        )
        .create();

    let output = nestodo(&server, &["add", &"x".repeat(2001)]);

    assert_eq!(output.status.code(), Some(1));
    assert_eq!(
        stderr(&output),
        "error: Title must be 2000 characters or fewer\n"
    );
}

#[test]
fn replaces_control_characters_in_server_errors_so_a_response_cannot_drive_the_terminal() {
    let mut server = server();
    api(&mut server, "GET", "/api/v1/todos")
        .with_status(500)
        .with_body(r#"{"error":"internal","message":"\u001b]0;pwned\u0007Try\nagain"}"#)
        .create();

    let output = nestodo(&server, &["list"]);

    assert_eq!(output.status.code(), Some(1));
    assert_eq!(
        stderr(&output),
        "error: the server returned 500: \u{FFFD}]0;pwned\u{FFFD}Try again\n"
    );
}

#[test]
fn moves_several_todos_behind_an_anchor_in_the_order_given() {
    let mut server = server();
    outline(&mut server);
    let first = patch(
        &mut server,
        10,
        json!({ "parentId": 4, "index": 2 }),
        stored(10, Some(4), 2, "Draft the release notes", true),
    );
    let second = patch(
        &mut server,
        7,
        json!({ "parentId": 4, "index": 2 }),
        stored(7, Some(4), 2, "Show the CLI list as a tree", false),
    );

    let output = nestodo(&server, &["mv", "10", "7", "--after", "8"]);

    assert!(output.status.success(), "{}", stderr(&output));
    first.assert();
    second.assert();
    assert_eq!(
        stdout(&output),
        "Moved 10 to Home › Work › v2 release\nMoved 7 to Home › Work › v2 release\n"
    );
}

#[test]
fn moving_after_a_later_sibling_sends_the_index_it_ends_up_at_once_taken_out() {
    let mut server = server();
    outline(&mut server);
    let moved = patch(
        &mut server,
        7,
        json!({ "parentId": 4, "index": 2 }),
        stored(7, Some(4), 2, "Show the CLI list as a tree", false),
    );

    let output = nestodo(&server, &["mv", "7", "--after", "9"]);

    assert!(output.status.success(), "{}", stderr(&output));
    moved.assert();
}

#[test]
fn moving_to_the_current_parent_sends_the_end_index_since_a_bare_parent_id_moves_nothing() {
    let mut server = server();
    outline(&mut server);
    let same_parent = patch(
        &mut server,
        7,
        json!({ "parentId": 4, "index": 3 }),
        stored(7, Some(4), 3, "Show the CLI list as a tree", false),
    );
    let new_parent = patch(
        &mut server,
        5,
        json!({ "parentId": 4, "index": 4 }),
        stored(5, Some(4), 4, "Prepare for the 1on1", false),
    );

    let output = nestodo(&server, &["mv", "7", "5", "--to", "4"]);

    assert!(output.status.success(), "{}", stderr(&output));
    same_parent.assert();
    new_parent.assert();
    assert_eq!(
        stdout(&output),
        "Moved 7 to Home › Work › v2 release\nMoved 5 to Home › Work › v2 release\n"
    );
}

#[test]
fn moves_into_a_todo_by_appending_and_to_the_top_level_by_following_a_top_level_todo() {
    let mut server = server();
    outline(&mut server);
    let into = patch(
        &mut server,
        18,
        json!({ "parentId": 2, "index": 0 }),
        stored(18, Some(2), 0, "Book the dentist", false),
    );
    let out = patch(
        &mut server,
        9,
        json!({ "parentId": null, "index": 2 }),
        stored(9, None, 2, "Build the web outline screen", false),
    );

    let output = nestodo(&server, &["mv", "18", "--to", "2"]);
    assert!(output.status.success(), "{}", stderr(&output));
    assert_eq!(stdout(&output), "Moved 18 to Home › Chores\n");

    let output = nestodo(&server, &["mv", "9", "--after", "2"]);
    assert!(output.status.success(), "{}", stderr(&output));
    assert_eq!(stdout(&output), "Moved 9 to Home\n");

    into.assert();
    out.assert();
}

#[test]
fn refuses_to_move_a_todo_into_its_own_subtree_before_changing_anything() {
    let mut server = server();
    outline(&mut server);
    let none = untouched(&mut server, "PATCH");

    let output = nestodo(&server, &["mv", "18", "1", "--to", "7"]);

    assert_eq!(output.status.code(), Some(1));
    assert_eq!(
        stderr(&output),
        "error: cannot move 1 into its own subtree\n"
    );
    none.assert();
}

#[test]
fn needs_somewhere_to_move_to() {
    let mut server = server();
    let none = untouched(&mut server, "PATCH");

    let output = nestodo(&server, &["mv", "7"]);

    assert_eq!(output.status.code(), Some(2));
    none.assert();
}

#[test]
fn indents_to_the_end_of_the_todo_above_and_outdents_to_right_after_the_parent() {
    let mut server = server();
    outline(&mut server);
    let indent = patch(
        &mut server,
        9,
        json!({ "parentId": 8, "index": 0 }),
        stored(9, Some(8), 0, "Build the web outline screen", false),
    );
    let indent_after_children = patch(
        &mut server,
        5,
        json!({ "parentId": 4, "index": 4 }),
        stored(5, Some(4), 4, "Prepare for the 1on1", false),
    );
    let outdent = patch(
        &mut server,
        8,
        json!({ "parentId": 1, "index": 1 }),
        stored(8, Some(1), 1, "Check the Android IME toolbar", false),
    );

    let output = nestodo(&server, &["indent", "9"]);
    assert!(output.status.success(), "{}", stderr(&output));
    assert_eq!(
        stdout(&output),
        "9 [ ] Build the web outline screen\n  under Home › Work › v2 release › Check the Android IME toolbar\n"
    );

    let output = nestodo(&server, &["indent", "5"]);
    assert!(output.status.success(), "{}", stderr(&output));
    assert_eq!(
        stdout(&output),
        "5 [ ] Prepare for the 1on1\n  under Home › Work › v2 release\n"
    );

    let output = nestodo(&server, &["outdent", "8"]);
    assert!(output.status.success(), "{}", stderr(&output));
    assert_eq!(
        stdout(&output),
        "8 [ ] Check the Android IME toolbar\n  under Home › Work\n"
    );

    indent.assert();
    indent_after_children.assert();
    outdent.assert();
}

#[test]
fn marks_done_and_undone_through_completed_so_the_server_keeps_the_first_completion_time() {
    let mut server = server();
    outline(&mut server);
    let done = patch(
        &mut server,
        7,
        json!({ "completed": true }),
        stored(7, Some(4), 0, "Show the CLI list as a tree", true),
    );
    let undone = patch(
        &mut server,
        10,
        json!({ "completed": false }),
        stored(10, Some(4), 3, "Draft the release notes", false),
    );

    let output = nestodo(&server, &["done", "7"]);
    assert!(output.status.success(), "{}", stderr(&output));
    assert_eq!(stdout(&output), "7 [x] Show the CLI list as a tree\n");
    assert!(nestodo(&server, &["undo", "10"]).status.success());
    done.assert();
    undone.assert();
}

#[test]
fn refuses_to_complete_open_todos_under_a_todo_unless_told_to_with_r() {
    let mut server = server();
    outline(&mut server);
    let none = untouched(&mut server, "PATCH");

    let output = nestodo(&server, &["done", "18", "4"]);

    assert_eq!(output.status.code(), Some(1));
    assert_eq!(
        stderr(&output),
        "error: 4 has 3 open todos under it, so pass -r to mark them done too\n"
    );
    none.assert();
}

#[test]
fn completes_a_whole_branch_with_one_request_because_the_server_completes_what_is_under_it() {
    let mut server = server();
    outline(&mut server);
    let parent = patch(
        &mut server,
        4,
        json!({ "completed": true }),
        stored(4, Some(1), 0, "v2 release", true),
    );
    let children = api(
        &mut server,
        "PATCH",
        Matcher::Regex(r"^/api/v1/todos/(7|8|9|10)$".into()),
    )
    .expect(0)
    .create();

    let output = nestodo(&server, &["done", "-r", "4"]);

    assert!(output.status.success(), "{}", stderr(&output));
    assert_eq!(stdout(&output), "4 [x] v2 release  4/4\n");
    parent.assert();
    children.assert();
}

#[test]
fn checks_every_id_before_changing_any_so_a_typo_does_not_leave_half_the_work_done() {
    let mut server = server();
    outline(&mut server);
    let none = untouched(&mut server, "PATCH");

    let output = nestodo(&server, &["done", "7", "42"]);

    assert_eq!(output.status.code(), Some(1));
    assert!(
        stderr(&output).contains("todo 42 not found"),
        "{}",
        stderr(&output)
    );
    none.assert();
}

#[test]
fn edits_only_the_title() {
    let mut server = server();
    outline(&mut server);
    let edit = patch(
        &mut server,
        5,
        json!({ "title": "Prepare for the 1on1" }),
        stored(5, Some(1), 1, "Prepare for the 1on1", false),
    );

    let output = nestodo(&server, &["edit", "5", "--title", "Prepare for the 1on1"]);

    assert!(output.status.success(), "{}", stderr(&output));
    edit.assert();
    assert_eq!(stdout(&output), "5 [ ] Prepare for the 1on1\n");
}

#[test]
fn edit_without_anything_to_change_says_what_it_can_change_and_sends_nothing() {
    let output = nestodo_sending_nothing(&["edit", "3"]);

    assert_eq!(output.status.code(), Some(2));
    assert!(
        stderr(&output).starts_with(
            "error: the following required arguments were not provided:\n  <--title <TITLE>|--icon <EMOJI>|--no-icon>\n"
        ),
        "{}",
        stderr(&output)
    );
}

#[test]
fn lists_icons_before_titles_but_not_typed_ones_it_cannot_draw_while_json_passes_all_on() {
    let mut server = server();
    listing(
        &mut server,
        json!([
            with_icon(item(2, None, 0, "Groceries", false), "🛒"),
            with_icon(item(3, Some(2), 0, "Milk", false), "line:cart:green"),
            item(4, None, 1, "Book the dentist", false),
        ]),
    );

    let output = nestodo(&server, &["list"]);
    assert!(output.status.success(), "{}", stderr(&output));
    assert_eq!(
        stdout(&output),
        "Home\n2 [ ] ├── 🛒 Groceries  0/1\n3 [ ] │   └── Milk\n4 [ ] └── Book the dentist\n"
    );

    let output = nestodo(&server, &["list", "--json"]);
    assert!(output.status.success(), "{}", stderr(&output));
    assert_eq!(
        serde_json::from_str::<Value>(&stdout(&output)).unwrap(),
        json!([
            { "id": 2, "title": "Groceries", "icon": "🛒", "completed": false, "collapsed": false, "children": [
                { "id": 3, "title": "Milk", "icon": "line:cart:green", "completed": false, "collapsed": false, "children": [] },
            ]},
            { "id": 4, "title": "Book the dentist", "icon": null, "completed": false, "collapsed": false, "children": [] },
        ])
    );
}

const MIKE: &str = "3f6c2a1e-8b4d-4c2a-9e7f-1a2b3c4d5e6f";
const POCHI: &str = "9d1e7b20-5a3c-4f6e-8b2d-0c4a6e8f1b3d";
const DELETED: &str = "0b7e5c3a-1d2f-4e6a-9c8b-7a5d3f1e2c4b";

fn image(id: &str) -> String {
    format!("image:{id}")
}

fn icon_list(server: &mut ServerGuard, requests: usize) -> Mock {
    api(server, "GET", "/api/v1/icons")
        .with_body(
            json!({ "icons": [
                { "id": MIKE, "name": "ミケ", "url": format!("/api/v1/icons/{MIKE}/image") },
                { "id": POCHI, "name": "ポチ", "url": format!("/api/v1/icons/{POCHI}/image") },
            ]})
            .to_string(),
        )
        .expect(requests)
        .create()
}

#[test]
fn lists_an_image_icon_by_its_name_where_an_emoji_goes_and_nothing_for_one_deleted_elsewhere() {
    let mut server = server();
    listing(
        &mut server,
        json!([
            with_icon(item(1, None, 0, "Pets", false), "🐈"),
            with_icon(item(2, Some(1), 0, "ミケの予防接種", false), &image(MIKE)),
            with_icon(item(3, Some(1), 1, "ポチの散歩", true), &image(POCHI)),
            with_icon(item(4, None, 1, "Old photo", false), &image(DELETED)),
        ]),
    );
    let icons = icon_list(&mut server, 1);

    let output = nestodo(&server, &["list"]);

    assert!(output.status.success(), "{}", stderr(&output));
    icons.assert();
    assert_eq!(
        stdout(&output),
        "Home\n\
         1 [ ] ├── 🐈 Pets  1/2\n\
         2 [ ] │   ├── [ミケ] ミケの予防接種\n\
         3 [x] │   └── [ポチ] ポチの散歩\n\
         4 [ ] └── Old photo\n"
    );
}

#[test]
fn asks_for_the_icon_list_only_when_a_printed_row_has_an_image_so_other_listings_cost_no_extra_request()
 {
    let mut server = server();
    listing(
        &mut server,
        json!([
            item(1, None, 0, "Pets", false),
            with_icon(item(2, Some(1), 0, "ミケの予防接種", false), &image(MIKE)),
            with_icon(item(3, None, 1, "Groceries", false), "🛒"),
            item(4, Some(3), 0, "Milk", false),
        ]),
    );
    let icons = icon_list(&mut server, 0);

    for args in [&["list", "3"][..], &["list", "-d", "1"], &["show", "2"]] {
        let output = nestodo(&server, args);
        assert!(output.status.success(), "{args:?}: {}", stderr(&output));
    }
    icons.assert();
}

#[test]
fn json_gives_scripts_the_image_icon_as_stored_without_asking_for_names_it_does_not_print() {
    let mut server = server();
    listing(
        &mut server,
        json!([with_icon(
            item(2, None, 0, "ミケの予防接種", false),
            &image(MIKE)
        )]),
    );
    let icons = icon_list(&mut server, 0);

    let output = nestodo(&server, &["list", "--json"]);

    assert!(output.status.success(), "{}", stderr(&output));
    icons.assert();
    assert_eq!(
        serde_json::from_str::<Value>(&stdout(&output)).unwrap(),
        json!([
            { "id": 2, "title": "ミケの予防接種", "icon": image(MIKE), "completed": false, "collapsed": false, "children": [] },
        ])
    );
}

#[test]
fn still_lists_the_todos_without_image_names_when_the_icon_list_fails_as_on_an_older_server() {
    for (status, body) in [
        (404, r#"{"error":"not_found","message":"Not found"}"#),
        (500, ""),
    ] {
        let mut server = server();
        listing(
            &mut server,
            json!([
                with_icon(item(1, None, 0, "ミケの予防接種", false), &image(MIKE)),
                with_icon(item(2, None, 1, "Groceries", false), "🛒"),
            ]),
        );
        let icons = api(&mut server, "GET", "/api/v1/icons")
            .with_status(status)
            .with_body(body)
            .create();

        let output = nestodo(&server, &["list"]);

        assert!(output.status.success(), "{status}: {}", stderr(&output));
        icons.assert();
        assert_eq!(
            stdout(&output),
            "Home\n1 [ ] ├── ミケの予防接種\n2 [ ] └── 🛒 Groceries\n",
            "{status}"
        );
        assert_eq!(stderr(&output), "", "{status}");
    }
}

#[test]
fn shows_image_names_on_every_row_a_change_prints_with_one_icon_list_request_for_all_of_them() {
    let mut server = server();
    listing(
        &mut server,
        json!([
            with_icon(item(1, None, 0, "ミケの予防接種", false), &image(MIKE)),
            with_icon(item(2, None, 1, "ポチの散歩", false), &image(POCHI)),
        ]),
    );
    let done = [(1, 0, "ミケの予防接種", MIKE), (2, 1, "ポチの散歩", POCHI)].map(
        |(id, position, title, icon)| {
            patch(
                &mut server,
                id,
                json!({ "completed": true }),
                json!({ "todo": with_icon(item(id, None, position, title, true), &image(icon)) })
                    .to_string(),
            )
        },
    );
    let icons = icon_list(&mut server, 1);

    let output = nestodo(&server, &["done", "1", "2"]);

    assert!(output.status.success(), "{}", stderr(&output));
    for mock in done {
        mock.assert();
    }
    icons.assert();
    assert_eq!(
        stdout(&output),
        "1 [x] [ミケ] ミケの予防接種\n2 [x] [ポチ] ポチの散歩\n"
    );
}

#[test]
fn shows_the_image_name_after_an_edit_or_a_move_and_never_sends_the_icon_back() {
    let mut server = server();
    listing(
        &mut server,
        json!([
            item(1, None, 0, "Pets", false),
            with_icon(item(2, None, 1, "ミケの予防接種", false), &image(MIKE)),
        ]),
    );
    let edit = patch(
        &mut server,
        2,
        json!({ "title": "ミケのワクチン" }),
        json!({ "todo": with_icon(item(2, None, 1, "ミケのワクチン", false), &image(MIKE)) })
            .to_string(),
    );
    let indent = patch(
        &mut server,
        2,
        json!({ "parentId": 1, "index": 0 }),
        json!({ "todo": with_icon(item(2, Some(1), 0, "ミケの予防接種", false), &image(MIKE)) })
            .to_string(),
    );
    let icons = icon_list(&mut server, 2);

    let output = nestodo(&server, &["edit", "2", "--title", "ミケのワクチン"]);
    assert!(output.status.success(), "{}", stderr(&output));
    assert_eq!(stdout(&output), "2 [ ] [ミケ] ミケのワクチン\n");

    let output = nestodo(&server, &["indent", "2"]);
    assert!(output.status.success(), "{}", stderr(&output));
    assert_eq!(
        stdout(&output),
        "2 [ ] [ミケ] ミケの予防接種\n  under Home › Pets\n"
    );

    edit.assert();
    indent.assert();
    icons.assert();
}

#[test]
fn adds_a_todo_with_its_icon_in_one_request_and_shows_the_icon_before_the_title() {
    let mut server = server();
    let list = untouched(&mut server, "GET");
    let create = api(&mut server, "POST", "/api/v1/todos")
        .match_body(Matcher::Json(json!({ "title": "Buy milk", "icon": "🥛" })))
        .with_status(201)
        .with_body(
            json!({ "todo": with_icon(item(19, None, 3, "Buy milk", false), "🥛") }).to_string(),
        )
        .create();

    let output = nestodo(&server, &["add", "Buy milk", "--icon", "🥛"]);

    assert!(output.status.success(), "{}", stderr(&output));
    create.assert();
    list.assert();
    assert_eq!(stdout(&output), "19 [ ] 🥛 Buy milk\n  under Home\n");
}

#[test]
fn sets_only_the_icon_so_the_title_need_not_be_retyped_and_cannot_be_changed_by_mistake() {
    let mut server = server();
    outline(&mut server);
    let edit = patch(
        &mut server,
        5,
        json!({ "icon": "🗓\u{fe0f}" }),
        json!({ "todo": with_icon(item(5, Some(1), 1, "Prepare for the 1on1", false), "🗓\u{fe0f}") })
            .to_string(),
    );

    let output = nestodo(&server, &["edit", "5", "--icon", "🗓\u{fe0f}"]);

    assert!(output.status.success(), "{}", stderr(&output));
    edit.assert();
    assert_eq!(stdout(&output), "5 [ ] 🗓\u{fe0f} Prepare for the 1on1\n");
}

#[test]
fn removes_the_icon_by_sending_null_which_the_server_reads_as_remove_rather_than_leave_alone() {
    let mut server = server();
    listing(
        &mut server,
        json!([with_icon(
            item(18, None, 0, "Book the dentist", false),
            "🦷"
        )]),
    );
    let edit = patch(
        &mut server,
        18,
        json!({ "icon": null }),
        stored(18, None, 0, "Book the dentist", false),
    );

    let output = nestodo(&server, &["edit", "18", "--no-icon"]);

    assert!(output.status.success(), "{}", stderr(&output));
    edit.assert();
    assert_eq!(stdout(&output), "18 [ ] Book the dentist\n");
}

#[test]
fn edits_the_title_without_sending_the_icon_back_so_a_typed_icon_from_a_newer_app_survives() {
    let mut server = server();
    listing(
        &mut server,
        json!([with_icon(
            item(3, None, 0, "Groceries", false),
            "line:cart:green"
        )]),
    );
    let edit = patch(
        &mut server,
        3,
        json!({ "title": "Weekly groceries" }),
        json!({ "todo": with_icon(item(3, None, 0, "Weekly groceries", false), "line:cart:green") })
            .to_string(),
    );

    let output = nestodo(&server, &["edit", "3", "--title", "Weekly groceries"]);

    assert!(output.status.success(), "{}", stderr(&output));
    edit.assert();
    assert_eq!(stdout(&output), "3 [ ] Weekly groceries\n");
}

#[test]
fn edits_title_and_icon_in_one_request_so_the_server_applies_both_or_neither() {
    let mut server = server();
    outline(&mut server);
    let edit = patch(
        &mut server,
        18,
        json!({ "title": "Dentist at 3pm", "icon": "🦷" }),
        json!({ "todo": with_icon(item(18, None, 2, "Dentist at 3pm", false), "🦷") }).to_string(),
    );

    let output = nestodo(
        &server,
        &["edit", "18", "--title", "Dentist at 3pm", "--icon", "🦷"],
    );

    assert!(output.status.success(), "{}", stderr(&output));
    edit.assert();
    assert_eq!(stdout(&output), "18 [ ] 🦷 Dentist at 3pm\n");
}

#[test]
fn trims_the_icon_like_the_apps_icon_field_so_a_pasted_space_is_not_refused() {
    let mut server = server();
    outline(&mut server);
    let create = api(&mut server, "POST", "/api/v1/todos")
        .match_body(Matcher::Json(json!({ "title": "Buy milk", "icon": "🥛" })))
        .with_status(201)
        .with_body(
            json!({ "todo": with_icon(item(19, None, 3, "Buy milk", false), "🥛") }).to_string(),
        )
        .create();
    let edit = patch(
        &mut server,
        18,
        json!({ "icon": "🦷" }),
        json!({ "todo": with_icon(item(18, None, 2, "Book the dentist", false), "🦷") })
            .to_string(),
    );

    for args in [
        &["add", "Buy milk", "--icon", " 🥛\n"][..],
        &["edit", "18", "--icon", "🦷 "],
    ] {
        let output = nestodo(&server, args);
        assert!(output.status.success(), "{}", stderr(&output));
    }
    create.assert();
    edit.assert();
}

#[test]
fn leaves_judging_icons_to_the_server_so_newer_emoji_work_and_shows_its_refusal() {
    let mut server = server();
    outline(&mut server);
    let refused = api(&mut server, "PATCH", "/api/v1/todos/5")
        .match_body(Matcher::Json(json!({ "icon": "a" })))
        .with_status(400)
        .with_body(
            r#"{"error":"Validation failed","issues":[{"slot":"body","issues":[{"message":"Icon must be one emoji","path":"icon"}]}]}"#,
        )
        .create();

    let output = nestodo(&server, &["edit", "5", "--icon", "a"]);

    assert_eq!(output.status.code(), Some(1));
    refused.assert();
    assert_eq!(stderr(&output), "error: Icon must be one emoji\n");
}

#[test]
fn refuses_icon_with_no_icon_because_it_cannot_tell_which_was_meant_and_sends_nothing() {
    let output = nestodo_sending_nothing(&["edit", "5", "--icon", "🛒", "--no-icon"]);

    assert_eq!(output.status.code(), Some(2));
    assert!(
        stderr(&output)
            .starts_with("error: the argument '--icon <EMOJI>' cannot be used with '--no-icon'\n"),
        "{}",
        stderr(&output)
    );
}

#[test]
fn deletes_a_todo_without_asking_for_confirmation_like_the_web_ui() {
    let mut server = server();
    outline(&mut server);
    let delete = api(&mut server, "DELETE", "/api/v1/todos/18")
        .with_status(204)
        .create();

    let output = nestodo(&server, &["rm", "18"]);

    assert!(output.status.success(), "{}", stderr(&output));
    delete.assert();
    assert_eq!(stdout(&output), "Deleted todo 18.\n");
}

#[test]
fn refuses_to_delete_todos_under_a_todo_unless_told_to_with_r() {
    let mut server = server();
    outline(&mut server);
    let none = untouched(&mut server, "DELETE");

    let output = nestodo(&server, &["rm", "18", "1"]);

    assert_eq!(output.status.code(), Some(1));
    assert_eq!(
        stderr(&output),
        "error: 1 has 6 todos under it, so pass -r to delete them too\n"
    );
    none.assert();
}

#[test]
fn deletes_a_whole_branch_with_one_request_because_the_server_takes_the_subtree() {
    let mut server = server();
    outline(&mut server);
    let branch = api(&mut server, "DELETE", "/api/v1/todos/1?recursive=true")
        .with_status(204)
        .create();
    let below = api(
        &mut server,
        "DELETE",
        Matcher::Regex(r"^/api/v1/todos/(4|5|7|8|9|10)$".into()),
    )
    .expect(0)
    .create();

    let output = nestodo(&server, &["rm", "-r", "1", "7"]);

    assert!(output.status.success(), "{}", stderr(&output));
    assert_eq!(stdout(&output), "Deleted todo 1 and 6 under it.\n");
    branch.assert();
    below.assert();
}

fn recent(server: &mut ServerGuard, limit: u32, items: Value) -> Mock {
    api(
        server,
        "GET",
        format!("/api/v1/recent?limit={limit}").as_str(),
    )
    .with_body(json!({ "items": items }).to_string())
    .create()
}

#[test]
fn lists_the_20_todos_worked_on_last_with_when_in_local_time_what_happened_and_where_each_sits() {
    let mut server = server();
    outline(&mut server);
    let asked = recent(
        &mut server,
        20,
        json!([
            { "id": 10, "kind": "completed", "at": "2026-12-10T06:54:00Z", "via": null },
            { "id": 4, "kind": "commented", "at": "2026-12-10T06:30:00.000Z", "via": "mcp" },
            { "id": 42, "kind": "renamed", "at": "2026-12-10T06:00:00Z", "via": null },
            { "id": 18, "kind": "comment_edited", "at": "2026-12-09T15:00:00.000Z", "via": "app" },
        ]),
    );

    let output = nestodo(&server, &["recent"]);

    assert!(output.status.success(), "{}", stderr(&output));
    asked.assert();
    assert_eq!(
        stdout(&output),
        "2026-12-10 15:54  completed         10 [x] Draft the release notes  under Home › Work › v2 release\n\
         2026-12-10 15:30  Claude commented   4 [ ] v2 release  1/4  under Home › Work\n\
         2026-12-10 00:00  edited a comment  18 [ ] Book the dentist  under Home\n"
    );
}

#[test]
fn asks_for_as_many_as_n_says_and_refuses_more_than_the_server_lists_before_sending_anything() {
    let mut server = server();
    listing(&mut server, json!([]));
    let asked = recent(&mut server, 200, json!([]));

    let output = nestodo(&server, &["recent", "-n", "200"]);

    assert!(output.status.success(), "{}", stderr(&output));
    asked.assert();
    assert_eq!(stdout(&output), "No todos here yet.\n");
    for n in ["0", "201"] {
        let output = nestodo_sending_nothing(&["recent", "-n", n]);
        assert_eq!(output.status.code(), Some(2), "{n}");
    }
}

#[test]
fn shows_image_icons_in_recent_work_by_name_as_list_does() {
    let mut server = server();
    listing(
        &mut server,
        json!([
            item(1, None, 0, "Pets", false),
            with_icon(item(2, Some(1), 0, "ミケの予防接種", false), &image(MIKE)),
        ]),
    );
    recent(
        &mut server,
        20,
        json!([{ "id": 2, "kind": "created", "at": "2026-12-10T06:54:00Z", "via": null }]),
    );
    let icons = icon_list(&mut server, 1);

    let output = nestodo(&server, &["recent"]);

    assert!(output.status.success(), "{}", stderr(&output));
    icons.assert();
    assert_eq!(
        stdout(&output),
        "2026-12-10 15:54  added  2 [ ] [ミケ] ミケの予防接種  under Home › Pets\n"
    );
}

#[test]
fn json_gives_scripts_each_todo_worked_on_with_the_titles_above_it_and_the_time_as_sent() {
    let mut server = server();
    outline(&mut server);
    recent(
        &mut server,
        20,
        json!([
            { "id": 7, "kind": "renamed", "at": "2026-12-10T06:54:00Z", "via": null },
            { "id": 42, "kind": "created", "at": "2026-12-10T06:00:00Z", "via": null },
            { "id": 2, "kind": "commented", "at": "2026-12-09T15:00:00.000Z", "via": "mcp" },
        ]),
    );

    let output = nestodo(&server, &["recent", "--json"]);

    assert!(output.status.success(), "{}", stderr(&output));
    assert_eq!(
        serde_json::from_str::<Value>(&stdout(&output)).unwrap(),
        json!([
            { "id": 7, "title": "Show the CLI list as a tree", "path": ["Work", "v2 release"], "kind": "renamed", "at": "2026-12-10T06:54:00Z", "via": null },
            { "id": 2, "title": "Chores", "path": [], "kind": "commented", "at": "2026-12-09T15:00:00.000Z", "via": "mcp" },
        ])
    );
}

#[test]
fn does_not_follow_a_redirect_to_the_access_login_page() {
    let mut server = server();
    api(&mut server, "GET", "/api/v1/todos")
        .with_status(302)
        .with_header(
            "location",
            "https://family.cloudflareaccess.com/cdn-cgi/access/login/nestodo.example.com",
        )
        .create();

    let output = nestodo(&server, &["list"]);

    assert_eq!(output.status.code(), Some(1));
    assert!(
        stderr(&output).contains("refused the request (302)"),
        "{}",
        stderr(&output)
    );
}

#[test]
fn refuses_plain_http_to_a_remote_host() {
    let output = Command::new(env!("CARGO_BIN_EXE_nestodo"))
        .args(["--base-url", "http://nestodo.example.com", "list"])
        .output()
        .unwrap();
    assert_eq!(output.status.code(), Some(2));
}

#[test]
fn asks_for_a_server_instead_of_signing_in_to_one_the_user_did_not_choose() {
    for command in ["list", "login", "logout"] {
        let output = Command::new(env!("CARGO_BIN_EXE_nestodo"))
            .arg(command)
            .env_remove("NESTODO_BASE_URL")
            .output()
            .unwrap();
        assert_eq!(output.status.code(), Some(1), "{command}");
        assert!(
            stderr(&output).contains("NESTODO_BASE_URL"),
            "{command}: {}",
            stderr(&output)
        );
    }
}
