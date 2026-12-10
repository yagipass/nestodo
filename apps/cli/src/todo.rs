use std::collections::HashSet;
use std::fmt::Display;

use chrono::{DateTime, Local, NaiveDateTime, TimeZone};
use serde::{Deserialize, Serialize};

use crate::outline::Outline;

#[derive(Deserialize, Debug, Clone, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct Todo {
    pub id: u64,
    pub parent_id: Option<u64>,
    pub position: usize,
    pub title: String,
    pub icon: Option<String>,
    pub completed_at: Option<String>,
    pub collapsed: bool,
}

impl Todo {
    pub fn is_completed(&self) -> bool {
        self.completed_at.is_some()
    }
}

#[derive(Deserialize, Debug, Clone, PartialEq)]
pub struct Icon {
    pub id: String,
    pub name: String,
}

#[derive(Deserialize, Debug, Clone, PartialEq)]
pub struct Activity {
    pub id: u64,
    pub kind: String,
    pub at: String,
    pub via: Option<String>,
}

#[derive(Clone, Copy)]
pub struct Style {
    pub color: bool,
}

impl Style {
    fn paint(self, code: &str, text: &str) -> String {
        if self.color && !text.is_empty() {
            format!("\x1b[{code}m{text}\x1b[0m")
        } else {
            text.to_string()
        }
    }

    pub fn dim(self, text: &str) -> String {
        self.paint("2", text)
    }
}

pub struct View {
    pub depth: Option<u32>,
    pub active: bool,
}

impl View {
    fn children<'a>(&self, outline: &'a Outline, parent: Option<u64>) -> Vec<&'a Todo> {
        let mut children = outline.children(parent);
        if self.active {
            children.retain(|todo| !todo.is_completed());
        }
        children
    }

    fn stops_at(&self, depth: u32) -> bool {
        self.depth.is_some_and(|max| depth >= max)
    }
}

struct Line<'a> {
    todo: &'a Todo,
    prefix: String,
    faded: bool,
    hidden: usize,
}

struct Walk<'a> {
    outline: &'a Outline,
    view: &'a View,
    lines: Vec<Line<'a>>,
    seen: HashSet<u64>,
}

impl<'a> Walk<'a> {
    fn branch(&mut self, parent: Option<u64>, lead: &str, depth: u32, faded: bool) {
        let children: Vec<&Todo> = self
            .view
            .children(self.outline, parent)
            .into_iter()
            .filter(|todo| self.seen.insert(todo.id))
            .collect();
        let stops = self.view.stops_at(depth);
        for (index, todo) in children.iter().copied().enumerate() {
            let last = index + 1 == children.len();
            self.lines.push(Line {
                todo,
                prefix: format!("{lead}{}", if last { "└── " } else { "├── " }),
                faded,
                hidden: if stops {
                    self.view.children(self.outline, Some(todo.id)).len()
                } else {
                    0
                },
            });
            if !stops {
                let lead = format!("{lead}{}", if last { "    " } else { "│   " });
                self.branch(
                    Some(todo.id),
                    &lead,
                    depth + 1,
                    faded || todo.is_completed(),
                );
            }
        }
    }
}

fn walk<'a>(outline: &'a Outline, start: Option<&Todo>, view: &'a View) -> Vec<Line<'a>> {
    let mut walk = Walk {
        outline,
        view,
        lines: Vec::new(),
        seen: start.map(|todo| todo.id).into_iter().collect(),
    };
    walk.branch(start.map(|todo| todo.id), "", 1, false);
    walk.lines
}

pub fn listed<'a>(outline: &'a Outline, start: Option<&Todo>, view: &'a View) -> Vec<&'a Todo> {
    walk(outline, start, view)
        .into_iter()
        .map(|line| line.todo)
        .collect()
}

pub fn tree(
    outline: &Outline,
    start: Option<&Todo>,
    view: &View,
    icons: &[Icon],
    style: Style,
) -> String {
    let lines = walk(outline, start, view);
    let header = match start {
        Some(todo) => format!("{}  (#{})", outline.path(Some(todo.id)), todo.id),
        None => outline.path(None),
    };
    let mut out = vec![style.paint("1", &header)];
    if lines.is_empty() {
        out.push(style.dim("No todos here yet."));
    }
    let width = lines
        .iter()
        .map(|line| line.todo.id.to_string().len())
        .max()
        .unwrap_or(1);
    for line in &lines {
        let mut row = render(
            outline,
            line.todo,
            width,
            &line.prefix,
            line.faded,
            icons,
            style,
        );
        if line.hidden > 0 {
            row.push_str(&style.dim(&format!("  ▸ +{}", line.hidden)));
        }
        out.push(row);
    }
    out.join("\n")
}

pub fn row(outline: &Outline, todo: &Todo, icons: &[Icon], style: Style) -> String {
    render(outline, todo, 0, "", false, icons, style)
}

fn render(
    outline: &Outline,
    todo: &Todo,
    width: usize,
    prefix: &str,
    faded: bool,
    icons: &[Icon],
    style: Style,
) -> String {
    let faded = faded || todo.is_completed();
    let check = if todo.is_completed() { "[x]" } else { "[ ]" };
    let lead = format!("{:>width$} {check} ", todo.id);
    let children = outline.children(Some(todo.id));
    let title = match shown_icon(todo, icons) {
        Some(icon) => format!("{icon} {}", printable(&todo.title)),
        None => printable(&todo.title),
    };
    let mut line = if faded { style.dim(&lead) } else { lead };
    line.push_str(&style.dim(prefix));
    line.push_str(&if faded {
        style.dim(&title)
    } else if children.is_empty() {
        title
    } else {
        style.paint("1", &title)
    });
    if !children.is_empty() {
        let done = children.iter().filter(|child| child.is_completed()).count();
        line.push_str(&style.dim(&format!("  {done}/{}", children.len())));
    }
    line
}

pub fn has_image(todo: &Todo) -> bool {
    image_id(todo).is_some()
}

fn image_id(todo: &Todo) -> Option<&str> {
    todo.icon.as_deref()?.strip_prefix("image:")
}

fn shown_icon(todo: &Todo, icons: &[Icon]) -> Option<String> {
    if let Some(id) = image_id(todo) {
        return icons
            .iter()
            .find(|icon| icon.id == id)
            .map(|icon| format!("[{}]", printable(&icon.name)));
    }
    let typed = |icon: &str| {
        icon.split_once(':').is_some_and(|(kind, _)| {
            kind.as_bytes().first().is_some_and(u8::is_ascii_lowercase)
                && kind
                    .bytes()
                    .all(|b| matches!(b, b'a'..=b'z' | b'0'..=b'9' | b'_' | b'-'))
        })
    };
    todo.icon
        .as_deref()
        .filter(|icon| !typed(icon))
        .map(printable)
}

#[derive(Serialize)]
struct Node<'a> {
    id: u64,
    title: &'a str,
    icon: Option<&'a str>,
    completed: bool,
    collapsed: bool,
    children: Vec<Node<'a>>,
}

pub fn json(outline: &Outline, start: Option<&Todo>, view: &View) -> String {
    let mut seen = start.map(|todo| todo.id).into_iter().collect();
    let text = match start {
        Some(todo) => serde_json::to_string_pretty(&node(outline, todo, view, 0, &mut seen)),
        None => serde_json::to_string_pretty(&nodes(outline, None, view, 1, &mut seen)),
    };
    escaped(&text.expect("todos always serialize to JSON"))
}

fn escaped(text: &str) -> String {
    let mut out = String::new();
    for c in text.chars() {
        if ('\u{7f}'..='\u{9f}').contains(&c) || is_bidi_control(c) {
            out.push_str(&format!("\\u{:04x}", u32::from(c)));
        } else {
            out.push(c);
        }
    }
    out
}

fn nodes<'a>(
    outline: &'a Outline,
    parent: Option<u64>,
    view: &View,
    depth: u32,
    seen: &mut HashSet<u64>,
) -> Vec<Node<'a>> {
    let children: Vec<&Todo> = view
        .children(outline, parent)
        .into_iter()
        .filter(|todo| seen.insert(todo.id))
        .collect();
    children
        .into_iter()
        .map(|todo| node(outline, todo, view, depth, seen))
        .collect()
}

fn node<'a>(
    outline: &'a Outline,
    todo: &'a Todo,
    view: &View,
    depth: u32,
    seen: &mut HashSet<u64>,
) -> Node<'a> {
    Node {
        id: todo.id,
        title: &todo.title,
        icon: todo.icon.as_deref(),
        completed: todo.is_completed(),
        collapsed: todo.collapsed,
        children: if view.stops_at(depth) {
            Vec::new()
        } else {
            nodes(outline, Some(todo.id), view, depth + 1, seen)
        },
    }
}

fn found<'a>(
    outline: &'a Outline,
    activities: &'a [Activity],
) -> impl Iterator<Item = (&'a Activity, &'a Todo)> {
    activities
        .iter()
        .filter_map(|activity| Some((activity, outline.get(activity.id).ok()?)))
}

pub fn worked_on<'a>(outline: &'a Outline, activities: &'a [Activity]) -> Vec<&'a Todo> {
    found(outline, activities).map(|(_, todo)| todo).collect()
}

fn happened(activity: &Activity) -> String {
    match (activity.kind.as_str(), activity.via.as_deref()) {
        ("created", _) => "added".into(),
        ("commented", Some("mcp")) => "Claude commented".into(),
        ("comment_edited", _) => "edited a comment".into(),
        (kind, _) => printable(kind),
    }
}

pub fn recent<Tz: TimeZone>(
    outline: &Outline,
    activities: &[Activity],
    icons: &[Icon],
    style: Style,
    zone: &Tz,
) -> String
where
    Tz::Offset: Display,
{
    let rows: Vec<_> = found(outline, activities).collect();
    if rows.is_empty() {
        return style.dim("No todos here yet.");
    }
    let actions: Vec<String> = rows
        .iter()
        .map(|(activity, _)| happened(activity))
        .collect();
    let action_width = actions
        .iter()
        .map(|action| action.chars().count())
        .max()
        .unwrap_or(0);
    let id_width = rows
        .iter()
        .map(|(_, todo)| todo.id.to_string().len())
        .max()
        .unwrap_or(1);
    rows.iter()
        .zip(&actions)
        .map(|((activity, todo), action)| {
            format!(
                "{}  {action:<action_width$}  {}{}",
                time_in(&activity.at, zone),
                render(outline, todo, id_width, "", false, icons, style),
                style.dim(&format!("  under {}", outline.path(todo.parent_id)))
            )
        })
        .collect::<Vec<_>>()
        .join("\n")
}

#[derive(Serialize)]
struct Worked<'a> {
    id: u64,
    title: &'a str,
    path: Vec<&'a str>,
    kind: &'a str,
    at: &'a str,
    via: Option<&'a str>,
}

pub fn recent_json(outline: &Outline, activities: &[Activity]) -> String {
    let worked: Vec<Worked> = found(outline, activities)
        .map(|(activity, todo)| Worked {
            id: todo.id,
            title: &todo.title,
            path: outline.path_titles(todo.parent_id),
            kind: &activity.kind,
            at: &activity.at,
            via: activity.via.as_deref(),
        })
        .collect();
    escaped(&serde_json::to_string_pretty(&worked).expect("recent work always serializes to JSON"))
}

pub fn detail(outline: &Outline, todo: &Todo) -> String {
    let children = outline.children(Some(todo.id));
    let open = children
        .iter()
        .filter(|child| !child.is_completed())
        .count();
    let children = match children.len() {
        0 => "none".to_string(),
        total => format!("{open} open / {total}"),
    };
    let completed = todo
        .completed_at
        .as_deref()
        .map_or("no".to_string(), local_time);
    format!(
        "ID:        {}\nTitle:     {}\nParent:    {}\nCompleted: {completed}\nChildren:  {children}",
        todo.id,
        printable(&todo.title),
        outline.path(todo.parent_id)
    )
}

pub fn printable(text: &str) -> String {
    text.replace("\r\n", "\n")
        .chars()
        .map(|c| match c {
            '\t' | '\r' | '\n' => ' ',
            c if c.is_control() || is_bidi_control(c) => '\u{FFFD}',
            c => c,
        })
        .collect()
}

fn is_bidi_control(c: char) -> bool {
    matches!(
        c,
        '\u{61c}' | '\u{200e}' | '\u{200f}' | '\u{202a}'..='\u{202e}' | '\u{2066}'..='\u{2069}'
    )
}

fn local_time(utc: &str) -> String {
    time_in(utc, &Local)
}

fn time_in<Tz: TimeZone>(utc: &str, zone: &Tz) -> String
where
    Tz::Offset: Display,
{
    NaiveDateTime::parse_from_str(utc, "%Y-%m-%d %H:%M:%S")
        .map(|time| time.and_utc())
        .or_else(|_| DateTime::parse_from_rfc3339(utc).map(|time| time.to_utc()))
        .map_or_else(
            |_| printable(utc),
            |time| {
                time.with_timezone(zone)
                    .format("%Y-%m-%d %H:%M")
                    .to_string()
            },
        )
}

#[cfg(test)]
mod tests {
    use chrono::{FixedOffset, Utc};
    use serde_json::{Value, json};

    use super::*;

    const PLAIN: Style = Style { color: false };
    const COLOR: Style = Style { color: true };
    const ALL: View = View {
        depth: None,
        active: false,
    };

    fn todo(id: u64, parent: Option<u64>, position: usize, title: &str, done: bool) -> Todo {
        Todo {
            id,
            parent_id: parent,
            position,
            title: title.into(),
            icon: None,
            completed_at: done.then(|| "2026-10-20 09:00:00".into()),
            collapsed: false,
        }
    }

    fn sample() -> Outline {
        Outline::new(vec![
            todo(1, None, 0, "Work", false),
            todo(4, Some(1), 0, "v2 release", false),
            todo(7, Some(4), 0, "Show the CLI list as a tree", false),
            todo(10, Some(4), 1, "Draft the release notes", true),
            todo(5, Some(1), 1, "Prepare for the 1on1", false),
            todo(2, None, 1, "Chores", true),
            todo(11, Some(2), 0, "Milk", false),
            todo(18, None, 2, "Book the dentist", false),
        ])
    }

    #[test]
    fn draws_the_outline_as_a_tree_with_titles_last_so_wide_characters_cannot_misalign_it() {
        assert_eq!(
            tree(&sample(), None, &ALL, &[], PLAIN),
            "Home\n \
             1 [ ] ├── Work  0/2\n \
             4 [ ] │   ├── v2 release  1/2\n \
             7 [ ] │   │   ├── Show the CLI list as a tree\n\
             10 [x] │   │   └── Draft the release notes\n \
             5 [ ] │   └── Prepare for the 1on1\n \
             2 [x] ├── Chores  0/1\n\
             11 [ ] │   └── Milk\n\
             18 [ ] └── Book the dentist"
        );
    }

    #[test]
    fn starts_at_the_given_todo_and_says_where_that_is() {
        let outline = sample();
        assert_eq!(
            tree(&outline, Some(outline.get(4).unwrap()), &ALL, &[], PLAIN),
            "Home › Work › v2 release  (#4)\n \
             7 [ ] ├── Show the CLI list as a tree\n\
             10 [x] └── Draft the release notes"
        );
    }

    #[test]
    fn cuts_the_tree_at_the_depth_asked_for_and_says_how_much_is_hidden() {
        let view = View {
            depth: Some(1),
            active: false,
        };
        assert_eq!(
            tree(&sample(), None, &view, &[], PLAIN),
            "Home\n \
             1 [ ] ├── Work  0/2  ▸ +2\n \
             2 [x] ├── Chores  0/1  ▸ +1\n\
             18 [ ] └── Book the dentist"
        );
    }

    #[test]
    fn active_hides_finished_todos_with_everything_under_them_but_still_counts_them() {
        let view = View {
            depth: None,
            active: true,
        };
        assert_eq!(
            tree(&sample(), None, &view, &[], PLAIN),
            "Home\n \
             1 [ ] ├── Work  0/2\n \
             4 [ ] │   ├── v2 release  1/2\n \
             7 [ ] │   │   └── Show the CLI list as a tree\n \
             5 [ ] │   └── Prepare for the 1on1\n\
             18 [ ] └── Book the dentist"
        );
    }

    #[test]
    fn says_so_when_there_is_nothing_to_list() {
        assert_eq!(
            tree(&Outline::default(), None, &ALL, &[], PLAIN),
            "Home\nNo todos here yet."
        );
        let outline = sample();
        assert_eq!(
            tree(&outline, Some(outline.get(11).unwrap()), &ALL, &[], PLAIN),
            "Home › Chores › Milk  (#11)\nNo todos here yet."
        );
    }

    #[test]
    fn dims_open_todos_under_a_finished_one_because_finishing_the_parent_covers_them() {
        let colored = tree(&sample(), None, &ALL, &[], COLOR);
        let line = |title: &str| colored.lines().find(|line| line.contains(title)).unwrap();
        assert!(line("Milk").starts_with("\x1b[2m11 [ ] \x1b[0m"));
        assert!(line("Milk").contains("\x1b[2mMilk\x1b[0m"));
        assert!(line("dentist").starts_with("18 [ ] "));
        assert!(!tree(&sample(), None, &ALL, &[], PLAIN).contains('\x1b'));
    }

    #[test]
    fn json_nests_children_so_scripts_get_the_tree_without_rebuilding_it() {
        let outline = sample();
        let branch: Value =
            serde_json::from_str(&json(&outline, Some(outline.get(4).unwrap()), &ALL)).unwrap();
        assert_eq!(
            branch,
            json!({ "id": 4, "title": "v2 release", "icon": null, "completed": false, "collapsed": false, "children": [
                { "id": 7, "title": "Show the CLI list as a tree", "icon": null, "completed": false, "collapsed": false, "children": [] },
                { "id": 10, "title": "Draft the release notes", "icon": null, "completed": true, "collapsed": false, "children": [] },
            ]})
        );

        let view = View {
            depth: Some(1),
            active: true,
        };
        let home: Value = serde_json::from_str(&json(&outline, None, &view)).unwrap();
        assert_eq!(
            home,
            json!([
                { "id": 1, "title": "Work", "icon": null, "completed": false, "collapsed": false, "children": [] },
                { "id": 18, "title": "Book the dentist", "icon": null, "completed": false, "collapsed": false, "children": [] },
            ])
        );
    }

    #[test]
    fn replaces_control_characters_in_titles_so_a_stored_title_cannot_drive_the_terminal() {
        let stored = "Pay rent\u{1b}]52;c;aGk=\u{7}\r\u{1b}[2K\n\u{9b}2Kforged";
        let shown = "Pay rent\u{FFFD}]52;c;aGk=\u{FFFD} \u{FFFD}[2K \u{FFFD}2Kforged";
        let outline = Outline::new(vec![
            todo(1, None, 0, stored, false),
            todo(2, Some(1), 0, "child", false),
        ]);

        assert_eq!(
            tree(&outline, None, &ALL, &[], PLAIN),
            format!("Home\n1 [ ] └── {shown}  0/1\n2 [ ]     └── child")
        );
        assert_eq!(
            tree(&outline, Some(outline.get(2).unwrap()), &ALL, &[], PLAIN),
            format!("Home › {shown} › child  (#2)\nNo todos here yet.")
        );
        assert!(
            detail(&outline, outline.get(1).unwrap()).contains(&format!("\nTitle:     {shown}\n"))
        );
        assert!(
            detail(&outline, outline.get(2).unwrap())
                .contains(&format!("\nParent:    Home › {shown}\n"))
        );

        let exact: Value = serde_json::from_str(&json(&outline, None, &ALL)).unwrap();
        assert_eq!(exact[0]["title"], stored);
    }

    #[test]
    fn replaces_control_characters_in_finished_titles_too_as_list_shows_them_by_default() {
        let stored = "Pay rent\u{1b}]52;c;aGk=\u{7}";
        let shown = "Pay rent\u{FFFD}]52;c;aGk=\u{FFFD}";
        let outline = Outline::new(vec![
            todo(1, None, 0, stored, true),
            todo(2, Some(1), 0, stored, false),
        ]);

        assert_eq!(
            tree(&outline, None, &ALL, &[], PLAIN),
            format!("Home\n1 [x] └── {shown}  0/1\n2 [ ]     └── {shown}")
        );
        assert_eq!(
            row(&outline, outline.get(1).unwrap(), &[], PLAIN),
            format!("1 [x] {shown}  0/1")
        );
    }

    #[test]
    fn shows_tabs_and_old_line_breaks_in_titles_as_spaces_so_pasted_rows_do_not_look_corrupted() {
        let outline = Outline::new(vec![
            todo(1, None, 0, "Milk\t2L", false),
            todo(2, Some(1), 0, "buy\r\nmilk", false),
        ]);

        assert_eq!(
            tree(&outline, None, &ALL, &[], PLAIN),
            "Home\n1 [ ] └── Milk 2L  0/1\n2 [ ]     └── buy milk"
        );
        assert!(
            detail(&outline, outline.get(2).unwrap())
                .contains("\nTitle:     buy milk\nParent:    Home › Milk 2L\n")
        );
    }

    #[test]
    fn json_escapes_del_and_c1_so_terminals_never_get_them_raw_but_scripts_get_the_exact_title() {
        let stored = "Pay rent\u{9b}2J\u{7f}\u{9d}8;;https://evil.example\u{9c}click\u{9d}8;;\u{9c}\u{80}\u{9f}";
        let outline = Outline::new(vec![todo(1, None, 0, stored, false)]);
        let home = json(&outline, None, &ALL);
        let one = json(&outline, Some(outline.get(1).unwrap()), &ALL);

        for text in [&home, &one] {
            assert!(
                !text.chars().any(|c| ('\u{7f}'..='\u{9f}').contains(&c)),
                "{text:?}"
            );
        }
        assert_eq!(
            serde_json::from_str::<Value>(&home).unwrap()[0]["title"],
            stored
        );
        assert_eq!(
            serde_json::from_str::<Value>(&one).unwrap()["title"],
            stored
        );
    }

    #[test]
    fn replaces_bidi_controls_in_titles_so_a_stored_title_cannot_reorder_what_the_terminal_shows() {
        const BIDI: [char; 12] = [
            '\u{61c}', '\u{200e}', '\u{200f}', '\u{202a}', '\u{202b}', '\u{202c}', '\u{202d}',
            '\u{202e}', '\u{2066}', '\u{2067}', '\u{2068}', '\u{2069}',
        ];
        let stored = format!("Pay \u{202e}lin\u{202c} {}", String::from_iter(BIDI));
        let shown = format!("Pay \u{FFFD}lin\u{FFFD} {}", "\u{FFFD}".repeat(BIDI.len()));
        let family = "👨\u{200d}👩\u{200d}👧 dinner";
        let outline = Outline::new(vec![
            todo(1, None, 0, &stored, false),
            todo(2, Some(1), 0, family, false),
        ]);

        assert_eq!(
            tree(&outline, None, &ALL, &[], PLAIN),
            format!("Home\n1 [ ] └── {shown}  0/1\n2 [ ]     └── {family}")
        );
        assert!(
            detail(&outline, outline.get(2).unwrap())
                .contains(&format!("\nParent:    Home › {shown}\n"))
        );

        let text = json(&outline, None, &ALL);
        assert!(!text.contains(BIDI), "{text:?}");
        assert_eq!(
            serde_json::from_str::<Value>(&text).unwrap()[0]["title"],
            stored
        );
    }

    #[test]
    fn shows_a_completion_time_it_cannot_read_as_is_but_without_control_characters() {
        let mut done = todo(1, None, 0, "Milk", true);
        done.completed_at = Some("2026-10-20\u{1b}]52;c;aGk=\u{7}".into());
        let outline = Outline::new(vec![done]);

        assert!(
            detail(&outline, outline.get(1).unwrap())
                .contains("\nCompleted: 2026-10-20\u{FFFD}]52;c;aGk=\u{FFFD}\n")
        );
    }

    #[test]
    fn lists_a_todo_caught_in_a_parent_loop_once_instead_of_hanging() {
        let outline = Outline::new(vec![
            todo(2, Some(3), 0, "a", false),
            todo(3, Some(2), 0, "b", false),
        ]);
        let a = outline.get(2).unwrap();

        assert_eq!(
            tree(&outline, Some(a), &ALL, &[], PLAIN),
            "Home › b › a  (#2)\n3 [ ] └── b  0/1"
        );
        assert_eq!(
            serde_json::from_str::<Value>(&json(&outline, Some(a), &ALL)).unwrap(),
            json!({ "id": 2, "title": "a", "icon": null, "completed": false, "collapsed": false, "children": [
                { "id": 3, "title": "b", "icon": null, "completed": false, "collapsed": false, "children": [] },
            ]})
        );
        assert!(detail(&outline, a).contains("\nParent:    Home › a › b\n"));
    }

    fn with_icon(mut todo: Todo, icon: &str) -> Todo {
        todo.icon = Some(icon.into());
        todo
    }

    #[test]
    fn reads_a_todo_from_a_server_that_predates_icons_as_having_none() {
        let mut fields = json!({
            "id": 1, "parentId": null, "position": 0, "title": "Milk", "completedAt": null, "collapsed": false,
        });
        assert_eq!(
            serde_json::from_value::<Todo>(fields.clone()).unwrap().icon,
            None
        );
        fields["icon"] = json!("🥛");
        assert_eq!(
            serde_json::from_value::<Todo>(fields).unwrap().icon,
            Some("🥛".into())
        );
    }

    #[test]
    fn puts_the_icon_after_the_branch_and_before_the_title_so_ids_and_branches_stay_aligned() {
        let outline = Outline::new(vec![
            with_icon(todo(1, None, 0, "Chores", false), "🧹"),
            with_icon(
                todo(2, Some(1), 0, "Take out the trash", false),
                "🗑\u{fe0f}",
            ),
            todo(3, Some(1), 1, "Water the plants", false),
            with_icon(todo(18, None, 1, "Book the dentist", true), "🦷"),
        ]);

        assert_eq!(
            tree(&outline, None, &ALL, &[], PLAIN),
            "Home\n \
             1 [ ] ├── 🧹 Chores  0/2\n \
             2 [ ] │   ├── 🗑\u{fe0f} Take out the trash\n \
             3 [ ] │   └── Water the plants\n\
             18 [x] └── 🦷 Book the dentist"
        );
        assert_eq!(
            row(&outline, outline.get(18).unwrap(), &[], PLAIN),
            "18 [x] 🦷 Book the dentist"
        );
    }

    #[test]
    fn dims_the_icon_of_a_finished_todo_with_its_title_so_it_reads_as_done_like_the_rest_of_the_row()
     {
        let outline = Outline::new(vec![with_icon(
            todo(18, None, 0, "Book the dentist", true),
            "🦷",
        )]);

        assert!(
            tree(&outline, None, &ALL, &[], COLOR).ends_with("\x1b[2m🦷 Book the dentist\x1b[0m"),
            "{:?}",
            tree(&outline, None, &ALL, &[], COLOR)
        );
    }

    #[test]
    fn prints_nothing_for_a_typed_icon_meant_for_a_later_release_but_any_other_value_as_text() {
        for typed in ["line:cart:green", "image:3f6c2a1e", "a:", "x9_y-z:anything"] {
            let outline =
                Outline::new(vec![with_icon(todo(1, None, 0, "Groceries", false), typed)]);
            assert_eq!(
                tree(&outline, None, &ALL, &[], PLAIN),
                "Home\n1 [ ] └── Groceries",
                "{typed}"
            );
            assert_eq!(
                row(&outline, outline.get(1).unwrap(), &[], PLAIN),
                "1 [ ] Groceries",
                "{typed}"
            );
        }
        for shown in ["Line:cart", "1x:cart", ":cart", "line cart:"] {
            let outline =
                Outline::new(vec![with_icon(todo(1, None, 0, "Groceries", false), shown)]);
            assert_eq!(
                row(&outline, outline.get(1).unwrap(), &[], PLAIN),
                format!("1 [ ] {shown} Groceries")
            );
        }
    }

    #[test]
    fn replaces_control_characters_in_icons_too_so_a_stored_icon_cannot_drive_the_terminal() {
        let stored = "\u{1b}]52;c;aGk=\u{7}\u{202e}";
        let outline = Outline::new(vec![with_icon(todo(1, None, 0, "Milk", false), stored)]);

        assert_eq!(
            tree(&outline, None, &ALL, &[], PLAIN),
            "Home\n1 [ ] └── \u{FFFD}]52;c;aGk=\u{FFFD}\u{FFFD} Milk"
        );
        let text = json(&outline, None, &ALL);
        assert!(!text.contains('\u{202e}'), "{text:?}");
        assert_eq!(
            serde_json::from_str::<Value>(&text).unwrap()[0]["icon"],
            stored
        );
    }

    #[test]
    fn json_gives_scripts_the_icon_exactly_as_stored_even_a_typed_one_the_tree_hides() {
        let outline = Outline::new(vec![
            with_icon(todo(1, None, 0, "Groceries", false), "line:cart:green"),
            with_icon(todo(2, Some(1), 0, "Milk", false), "🥛"),
            todo(3, None, 1, "Book the dentist", false),
        ]);

        assert_eq!(
            serde_json::from_str::<Value>(&json(&outline, None, &ALL)).unwrap(),
            json!([
                { "id": 1, "title": "Groceries", "icon": "line:cart:green", "completed": false, "collapsed": false, "children": [
                    { "id": 2, "title": "Milk", "icon": "🥛", "completed": false, "collapsed": false, "children": [] },
                ]},
                { "id": 3, "title": "Book the dentist", "icon": null, "completed": false, "collapsed": false, "children": [] },
            ])
        );
    }

    const MIKE: &str = "3f6c2a1e-8b4d-4c2a-9e7f-1a2b3c4d5e6f";
    const POCHI: &str = "9d1e7b20-5a3c-4f6e-8b2d-0c4a6e8f1b3d";

    fn mike() -> Icon {
        Icon {
            id: MIKE.into(),
            name: "ミケ".into(),
        }
    }

    #[test]
    fn shows_an_image_icon_as_its_name_in_brackets_where_an_emoji_goes_since_a_terminal_cannot_draw_it()
     {
        let outline = Outline::new(vec![
            with_icon(
                todo(1, None, 0, "ミケの予防接種", false),
                &format!("image:{MIKE}"),
            ),
            with_icon(todo(2, None, 1, "Buy milk", false), "🥛"),
        ]);
        let icons = [mike()];

        assert_eq!(
            tree(&outline, None, &ALL, &icons, PLAIN),
            "Home\n1 [ ] ├── [ミケ] ミケの予防接種\n2 [ ] └── 🥛 Buy milk"
        );
        assert_eq!(
            row(&outline, outline.get(1).unwrap(), &icons, PLAIN),
            "1 [ ] [ミケ] ミケの予防接種"
        );
    }

    #[test]
    fn prints_nothing_for_an_image_not_in_the_list_or_another_typed_kind_since_neither_has_a_name_to_show()
     {
        for (icon, icons) in [
            (format!("image:{POCHI}"), vec![mike()]),
            (format!("image:{MIKE}"), vec![]),
            (format!("line:{MIKE}"), vec![mike()]),
        ] {
            let outline =
                Outline::new(vec![with_icon(todo(1, None, 0, "Groceries", false), &icon)]);
            assert_eq!(
                tree(&outline, None, &ALL, &icons, PLAIN),
                "Home\n1 [ ] └── Groceries",
                "{icon}"
            );
            assert_eq!(
                row(&outline, outline.get(1).unwrap(), &icons, PLAIN),
                "1 [ ] Groceries",
                "{icon}"
            );
        }
    }

    #[test]
    fn dims_the_image_name_of_a_finished_todo_like_an_emoji_so_the_row_still_reads_as_done() {
        let outline = Outline::new(vec![with_icon(
            todo(1, None, 0, "ミケの予防接種", true),
            &format!("image:{MIKE}"),
        )]);

        let shown = tree(&outline, None, &ALL, &[mike()], COLOR);
        assert!(
            shown.ends_with("\x1b[2m[ミケ] ミケの予防接種\x1b[0m"),
            "{shown:?}"
        );
    }

    #[test]
    fn replaces_control_characters_in_image_names_too_so_a_stored_name_cannot_drive_the_terminal() {
        let icons = [Icon {
            id: MIKE.into(),
            name: "ミケ\u{1b}[2J\u{202e}".into(),
        }];
        let outline = Outline::new(vec![with_icon(
            todo(1, None, 0, "Milk", false),
            &format!("image:{MIKE}"),
        )]);

        assert_eq!(
            row(&outline, outline.get(1).unwrap(), &icons, PLAIN),
            "1 [ ] [ミケ\u{FFFD}[2J\u{FFFD}] Milk"
        );
    }

    fn activity(id: u64, kind: &str, at: &str, via: Option<&str>) -> Activity {
        Activity {
            id,
            kind: kind.into(),
            at: at.into(),
            via: via.map(Into::into),
        }
    }

    fn tokyo() -> FixedOffset {
        FixedOffset::east_opt(9 * 3600).unwrap()
    }

    #[test]
    fn recent_says_when_in_the_local_zone_what_happened_and_where_each_todo_sits_with_ids_and_titles_lined_up()
     {
        let outline = sample();
        let activities = [
            activity(10, "completed", "2026-12-10T06:54:00Z", None),
            activity(4, "commented", "2026-12-10T06:30:00.000Z", Some("mcp")),
            activity(18, "created", "2026-12-09T15:00:00Z", None),
        ];

        assert_eq!(
            recent(&outline, &activities, &[], PLAIN, &tokyo()),
            "2026-12-10 15:54  completed         10 [x] Draft the release notes  under Home › Work › v2 release\n\
             2026-12-10 15:30  Claude commented   4 [ ] v2 release  1/2  under Home › Work\n\
             2026-12-10 00:00  added             18 [ ] Book the dentist  under Home"
        );
        assert!(
            recent(&outline, &activities, &[], COLOR, &tokyo())
                .ends_with("18 [ ] Book the dentist\x1b[2m  under Home\x1b[0m")
        );
    }

    #[test]
    fn says_what_happened_in_words_and_marks_only_the_comments_claude_wrote_as_claudes() {
        for (kind, via, words) in [
            ("created", None, "added"),
            ("renamed", None, "renamed"),
            ("completed", None, "completed"),
            ("reopened", None, "reopened"),
            ("commented", Some("app"), "commented"),
            ("commented", Some("mcp"), "Claude commented"),
            ("comment_edited", Some("app"), "edited a comment"),
            ("comment_edited", Some("mcp"), "edited a comment"),
            ("moved", None, "moved"),
            ("moved\u{1b}[2J\u{202e}", None, "moved\u{FFFD}[2J\u{FFFD}"),
        ] {
            assert_eq!(
                happened(&activity(18, kind, "2026-12-10T06:54:00Z", via)),
                words,
                "{kind} {via:?}"
            );
        }
    }

    #[test]
    fn recent_leaves_out_todos_deleted_since_the_server_listed_them_and_says_so_when_none_are_left()
    {
        let outline = sample();
        let gone = activity(42, "created", "2026-12-10T06:00:00Z", None);
        let dentist = activity(18, "created", "2026-12-09T15:00:00Z", None);

        assert_eq!(
            recent(&outline, std::slice::from_ref(&gone), &[], PLAIN, &Utc),
            "No todos here yet."
        );
        assert_eq!(recent_json(&outline, std::slice::from_ref(&gone)), "[]");
        let both = [gone, dentist];
        assert_eq!(
            recent(&outline, &both, &[], PLAIN, &Utc),
            "2026-12-09 15:00  added  18 [ ] Book the dentist  under Home"
        );
        assert_eq!(worked_on(&outline, &both), [outline.get(18).unwrap()]);
    }

    #[test]
    fn recent_shows_a_time_it_cannot_read_as_is_but_without_control_characters() {
        let outline = sample();
        let odd = activity(18, "created", "yesterday\u{1b}[2J", None);

        assert_eq!(
            recent(&outline, &[odd], &[], PLAIN, &Utc),
            "yesterday\u{FFFD}[2J  added  18 [ ] Book the dentist  under Home"
        );
    }

    #[test]
    fn recent_json_gives_scripts_the_exact_kind_time_and_titles_above_each_todo_without_raw_c1() {
        let stored = "Pay rent\u{9b}2J";
        let outline = Outline::new(vec![
            todo(1, None, 0, "Home chores", false),
            todo(4, Some(1), 0, stored, false),
        ]);
        let activities = [
            activity(4, "commented", "2026-12-10T06:30:00.000Z", Some("mcp")),
            activity(1, "created", "2026-12-09T15:00:00Z", None),
        ];

        let text = recent_json(&outline, &activities);

        assert!(!text.contains('\u{9b}'), "{text:?}");
        assert_eq!(
            serde_json::from_str::<Value>(&text).unwrap(),
            json!([
                { "id": 4, "title": stored, "path": ["Home chores"], "kind": "commented", "at": "2026-12-10T06:30:00.000Z", "via": "mcp" },
                { "id": 1, "title": "Home chores", "path": [], "kind": "created", "at": "2026-12-09T15:00:00Z", "via": null },
            ])
        );
    }

    #[test]
    fn shows_where_a_todo_sits_and_how_much_is_left_under_it() {
        let outline = sample();
        assert_eq!(
            detail(&outline, outline.get(4).unwrap()),
            "ID:        4\nTitle:     v2 release\nParent:    Home › Work\nCompleted: no\nChildren:  1 open / 2"
        );
        assert!(detail(&outline, outline.get(18).unwrap()).ends_with("Children:  none"));
    }
}
