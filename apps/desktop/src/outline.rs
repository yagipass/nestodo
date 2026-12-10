use std::cmp::Reverse;
use std::collections::{HashMap, HashSet};

use unicode_segmentation::UnicodeSegmentation;

use crate::title::query_tokens;
use crate::todos::{MAX_DEPTH, MAX_TITLE_LENGTH, utf16_len};
use crate::wire::Todo;

pub const ROOT: &str = "root";

pub type Key = String;

pub const END: usize = usize::MAX;

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Item {
    pub key: Key,
    pub title: String,
    pub comments: u64,
    pub icon: Option<String>,
    pub done: bool,
    pub collapsed: bool,
    pub children: Vec<Key>,
}

impl Item {
    fn new(key: &str, title: &str) -> Item {
        Item {
            key: key.to_owned(),
            title: title.to_owned(),
            comments: 0,
            icon: None,
            done: false,
            collapsed: false,
            children: Vec::new(),
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Outline {
    items: HashMap<Key, Item>,
}

impl Default for Outline {
    fn default() -> Self {
        Outline {
            items: HashMap::from([(ROOT.to_owned(), Item::new(ROOT, ""))]),
        }
    }
}

impl Outline {
    pub fn from_todos(todos: &[Todo], key_of: impl Fn(u64) -> Key) -> Outline {
        let mut outline = Outline::default();
        for todo in todos {
            let key = key_of(todo.id);
            let item = Item {
                done: todo.completed_at.is_some(),
                collapsed: todo.collapsed,
                comments: todo.comment_count,
                icon: todo.icon.clone(),
                ..Item::new(&key, &todo.title)
            };
            outline.items.insert(key, item);
        }
        for todo in todos {
            let parent = todo.parent_id.map_or_else(|| ROOT.to_owned(), &key_of);
            if let Some(item) = outline.items.get_mut(&parent) {
                item.children.push(key_of(todo.id));
            }
        }
        outline
    }

    #[must_use]
    pub fn get(&self, key: &str) -> Option<&Item> {
        self.items.get(key)
    }

    #[must_use]
    pub fn item(&self, key: &str) -> &Item {
        self.get(key)
            .unwrap_or_else(|| panic!("{key} is not in the outline"))
    }

    #[must_use]
    pub fn contains(&self, key: &str) -> bool {
        self.items.contains_key(key)
    }

    fn item_mut(&mut self, key: &str) -> &mut Item {
        self.items
            .get_mut(key)
            .unwrap_or_else(|| panic!("{key} is not in the outline"))
    }

    fn index_in(&self, parent: &str, key: &str) -> usize {
        self.item(parent)
            .children
            .iter()
            .position(|child| child == key)
            .unwrap_or_else(|| panic!("{key} is not a child of {parent}"))
    }

    fn insert_child(&mut self, parent: &str, index: usize, key: &str) {
        let children = &mut self.item_mut(parent).children;
        children.insert(index.min(children.len()), key.to_owned());
    }

    fn detach(&mut self, parent: &str, key: &str) {
        let index = self.index_in(parent, key);
        self.item_mut(parent).children.remove(index);
    }
}

#[must_use]
pub fn key_for(id: u64) -> Key {
    format!("t{id}")
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Op {
    Create {
        key: Key,
        parent: Key,
        index: usize,
        title: String,
    },
    Title {
        key: Key,
        title: String,
    },
    Update {
        key: Key,
        completed: Option<bool>,
        collapsed: Option<bool>,
    },
    Icon {
        key: Key,
        icon: Option<String>,
    },
    Move {
        key: Key,
        parent: Key,
        index: usize,
    },
    Delete {
        key: Key,
        removed: Vec<Key>,
    },
    Restore {
        key: Key,
        parent: Key,
        index: usize,
        items: Vec<Item>,
    },
}

impl Op {
    #[must_use]
    pub fn key(&self) -> &Key {
        match self {
            Op::Create { key, .. }
            | Op::Title { key, .. }
            | Op::Update { key, .. }
            | Op::Icon { key, .. }
            | Op::Move { key, .. }
            | Op::Delete { key, .. }
            | Op::Restore { key, .. } => key,
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Focus {
    pub key: Key,
    pub pos: usize,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Change {
    pub outline: Outline,
    pub ops: Vec<Op>,
    pub focus: Option<Focus>,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Row {
    pub key: Key,
    pub depth: usize,
    pub under: bool,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Destination {
    pub key: Key,
    pub title: String,
    pub path: Vec<String>,
}

fn focus(key: &str, pos: usize) -> Focus {
    Focus {
        key: key.to_owned(),
        pos,
    }
}

#[must_use]
pub fn caret_in(text: &str, pos: usize) -> usize {
    text.grapheme_indices(true)
        .map(|(at, _)| at)
        .find(|&at| at >= pos)
        .unwrap_or(text.len())
}

#[must_use]
pub fn parent_of(outline: &Outline, key: &str) -> Option<Key> {
    outline
        .items
        .values()
        .find(|item| item.children.iter().any(|child| child == key))
        .map(|item| item.key.clone())
}

#[must_use]
pub fn subtree(outline: &Outline, key: &str) -> Vec<Key> {
    let mut keys = vec![key.to_owned()];
    for child in &outline.item(key).children {
        keys.extend(subtree(outline, child));
    }
    keys
}

fn depth_of(outline: &Outline, key: &str) -> usize {
    let mut depth = 0;
    let mut current = key.to_owned();
    while current != ROOT {
        depth += 1;
        current = parent_of(outline, &current)
            .unwrap_or_else(|| panic!("{current} is not under the root"));
    }
    depth
}

fn height_of(outline: &Outline, key: &str) -> usize {
    outline
        .item(key)
        .children
        .iter()
        .map(|child| height_of(outline, child))
        .max()
        .unwrap_or(0)
        + 1
}

fn reopen_up(outline: &mut Outline, key: &str) {
    let mut current = Some(key.to_owned());
    while let Some(key) = current.filter(|key| key != ROOT) {
        outline.item_mut(&key).done = false;
        current = parent_of(outline, &key);
    }
}

fn complete_all(outline: &mut Outline, key: &str) {
    for key in subtree(outline, key) {
        outline.item_mut(&key).done = true;
    }
}

fn settle_move(outline: &mut Outline, key: &str, parent: &str) {
    if subtree(outline, key)
        .iter()
        .any(|key| !outline.item(key).done)
    {
        reopen_up(outline, parent);
    }
}

#[must_use]
pub fn open_under(outline: &Outline, key: &str) -> Vec<Key> {
    subtree(outline, key)
        .into_iter()
        .skip(1)
        .filter(|key| !outline.item(key).done)
        .collect()
}

struct RowWalk<'a> {
    outline: &'a Outline,
    show_done: bool,
    rows: Vec<Row>,
}

impl RowWalk<'_> {
    fn walk(&mut self, key: &str, depth: usize, under: bool) {
        let outline = self.outline;
        for child in &outline.item(key).children {
            let item = outline.item(child);
            if !self.show_done && item.done {
                continue;
            }
            self.rows.push(Row {
                key: child.clone(),
                depth,
                under,
            });
            if !item.collapsed {
                self.walk(child, depth + 1, under || item.done);
            }
        }
    }
}

#[must_use]
pub fn visible_rows(outline: &Outline, show_done: bool) -> Vec<Row> {
    let mut walk = RowWalk {
        outline,
        show_done,
        rows: Vec::new(),
    };
    walk.walk(ROOT, 0, false);
    walk.rows
}

#[must_use]
pub fn search_hits(outline: &Outline, rows: &[Row], query: &str) -> Vec<Key> {
    let q = query.trim().to_lowercase();
    if q.is_empty() {
        return Vec::new();
    }
    rows.iter()
        .filter(|row| outline.item(&row.key).title.to_lowercase().contains(&q))
        .map(|row| row.key.clone())
        .collect()
}

#[must_use]
pub fn next_hit(rows: &[Row], hits: &[Key], from: Option<&str>, step: isize) -> Option<Key> {
    let wrap = if step > 0 { hits.first() } else { hits.last() }?;
    let Some(at) = from.and_then(|from| rows.iter().position(|row| row.key == from)) else {
        return Some(wrap.clone());
    };
    let order: HashMap<&str, usize> = rows
        .iter()
        .enumerate()
        .map(|(index, row)| (row.key.as_str(), index))
        .collect();
    let ahead = |hit: &&Key| {
        order
            .get(hit.as_str())
            .is_some_and(|&index| if step > 0 { index > at } else { index < at })
    };
    let found = if step > 0 {
        hits.iter().find(ahead)
    } else {
        hits.iter().rev().find(ahead)
    };
    Some(found.unwrap_or(wrap).clone())
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Guide {
    pub through: Vec<bool>,
    pub stem: bool,
}

#[must_use]
pub fn guides(rows: &[Row]) -> Vec<Guide> {
    let mut followed = vec![false; rows.len()];
    let mut later: Vec<bool> = Vec::new();
    for (index, row) in rows.iter().enumerate().rev() {
        followed[index] = later.get(row.depth).copied().unwrap_or(false);
        later.resize(row.depth, false);
        later.push(true);
    }
    let mut open: Vec<bool> = Vec::new();
    rows.iter()
        .enumerate()
        .map(|(index, row)| {
            open.resize(row.depth, false);
            open.push(followed[index]);
            Guide {
                through: open[1..].to_vec(),
                stem: rows
                    .get(index + 1)
                    .is_some_and(|next| next.depth > row.depth),
            }
        })
        .collect()
}

fn shown_sibling(
    siblings: &[Key],
    from: usize,
    step: isize,
    shown: &HashSet<Key>,
) -> Option<usize> {
    let mut i = from.checked_add_signed(step)?;
    while let Some(sibling) = siblings.get(i) {
        if shown.contains(sibling) {
            return Some(i);
        }
        i = i.checked_add_signed(step)?;
    }
    None
}

#[must_use]
pub fn rename(outline: &Outline, key: &str, title: &str) -> Outline {
    let mut next = outline.clone();
    title.clone_into(&mut next.item_mut(key).title);
    next
}

#[must_use]
pub fn set_comments(outline: &Outline, key: &str, comments: u64) -> Outline {
    let mut next = outline.clone();
    if let Some(item) = next.items.get_mut(key) {
        item.comments = comments;
    }
    next
}

#[must_use]
pub fn set_icon(outline: &Outline, key: &str, icon: Option<&str>) -> Option<Change> {
    if outline.item(key).icon.as_deref() == icon {
        return None;
    }
    let icon = icon.map(str::to_owned);
    let mut next = outline.clone();
    next.item_mut(key).icon.clone_from(&icon);
    Some(Change {
        outline: next,
        ops: vec![Op::Icon {
            key: key.to_owned(),
            icon,
        }],
        focus: None,
    })
}

#[must_use]
pub fn icon_uses(outline: &Outline) -> HashMap<String, usize> {
    let mut uses = HashMap::new();
    for icon in outline.items.values().filter_map(|item| item.icon.as_ref()) {
        *uses.entry(icon.clone()).or_insert(0) += 1;
    }
    uses
}

#[must_use]
pub fn clear_icon(outline: &Outline, icon: &str) -> Outline {
    let mut next = outline.clone();
    for item in next.items.values_mut() {
        if item.icon.as_deref() == Some(icon) {
            item.icon = None;
        }
    }
    next
}

#[must_use]
pub fn split(
    outline: &Outline,
    key: &str,
    pos: usize,
    fresh: &str,
    shown: &HashSet<Key>,
) -> Change {
    let parent = parent_of(outline, key).unwrap_or_else(|| panic!("{key} has no parent"));
    let item = outline.item(key);
    let pos = caret_in(&item.title, pos);
    let mut next = outline.clone();
    if pos == 0 && !item.title.is_empty() {
        let index = next.index_in(&parent, key);
        next.items.insert(fresh.to_owned(), Item::new(fresh, ""));
        next.insert_child(&parent, index, fresh);
        reopen_up(&mut next, &parent);
        return Change {
            outline: next,
            ops: vec![Op::Create {
                key: fresh.to_owned(),
                parent,
                index,
                title: String::new(),
            }],
            focus: Some(focus(key, 0)),
        };
    }
    let (before, after) = item.title.split_at(pos);
    let into_children = after.is_empty()
        && !item.collapsed
        && item.children.iter().any(|child| shown.contains(child));
    let target = if into_children { key } else { parent.as_str() };
    before.clone_into(&mut next.item_mut(key).title);
    next.items.insert(fresh.to_owned(), Item::new(fresh, after));
    let index = if into_children {
        0
    } else {
        next.index_in(&parent, key) + 1
    };
    next.insert_child(target, index, fresh);
    reopen_up(&mut next, target);
    let mut ops = vec![Op::Create {
        key: fresh.to_owned(),
        parent: target.to_owned(),
        index,
        title: after.to_owned(),
    }];
    if !after.is_empty() {
        ops.push(Op::Title {
            key: key.to_owned(),
            title: before.to_owned(),
        });
    }
    Change {
        outline: next,
        ops,
        focus: Some(focus(fresh, 0)),
    }
}

#[must_use]
pub fn indent(outline: &Outline, key: &str, shown: &HashSet<Key>) -> Option<Change> {
    let parent = parent_of(outline, key)?;
    let siblings = &outline.item(&parent).children;
    let i = outline.index_in(&parent, key);
    let target = siblings[shown_sibling(siblings, i, -1, shown)?].clone();
    if depth_of(outline, &target) + height_of(outline, key) > MAX_DEPTH {
        return None;
    }
    let mut next = outline.clone();
    next.item_mut(&parent).children.remove(i);
    let index = next.item(&target).children.len();
    next.item_mut(&target).children.push(key.to_owned());
    settle_move(&mut next, key, &target);
    let mut ops = vec![Op::Move {
        key: key.to_owned(),
        parent: target.clone(),
        index,
    }];
    if next.item(&target).collapsed {
        next.item_mut(&target).collapsed = false;
        ops.push(Op::Update {
            key: target,
            completed: None,
            collapsed: Some(false),
        });
    }
    Some(Change {
        outline: next,
        ops,
        focus: None,
    })
}

#[must_use]
pub fn outdent(outline: &Outline, key: &str) -> Option<Change> {
    let parent = parent_of(outline, key)?;
    if parent == ROOT {
        return None;
    }
    let grandparent = parent_of(outline, &parent)?;
    let mut next = outline.clone();
    next.detach(&parent, key);
    let index = next.index_in(&grandparent, &parent) + 1;
    next.insert_child(&grandparent, index, key);
    settle_move(&mut next, key, &grandparent);
    Some(Change {
        outline: next,
        ops: vec![Op::Move {
            key: key.to_owned(),
            parent: grandparent,
            index,
        }],
        focus: None,
    })
}

#[must_use]
pub fn move_by(outline: &Outline, key: &str, step: isize, shown: &HashSet<Key>) -> Option<Change> {
    let parent = parent_of(outline, key)?;
    let from = outline.index_in(&parent, key);
    let index = shown_sibling(&outline.item(&parent).children, from, step, shown)?;
    let mut next = outline.clone();
    let children = &mut next.item_mut(&parent).children;
    children.remove(from);
    children.insert(index, key.to_owned());
    settle_move(&mut next, key, &parent);
    Some(Change {
        outline: next,
        ops: vec![Op::Move {
            key: key.to_owned(),
            parent,
            index,
        }],
        focus: None,
    })
}

fn walk_paths(
    outline: &Outline,
    parent: &str,
    path: &mut Vec<String>,
    visit: &mut impl FnMut(&Key, &Item, &[String]) -> bool,
) {
    for child in &outline.item(parent).children {
        let item = outline.item(child);
        if visit(child, item, path) {
            path.push(item.title.clone());
            walk_paths(outline, child, path, visit);
            path.pop();
        }
    }
}

#[must_use]
pub fn destinations(
    outline: &Outline,
    key: &str,
    show_done: bool,
    query: &str,
) -> Vec<Destination> {
    let q = query.trim().to_lowercase();
    let height = height_of(outline, key);
    let mut found = Vec::new();
    walk_paths(outline, ROOT, &mut Vec::new(), &mut |child, item, path| {
        if child == key || (!show_done && item.done) || path.len() + 1 + height > MAX_DEPTH {
            return false;
        }
        if !item.title.trim().is_empty() && item.title.to_lowercase().contains(&q) {
            found.push(Destination {
                key: child.clone(),
                title: item.title.clone(),
                path: path.to_vec(),
            });
        }
        true
    });
    found
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Found {
    pub key: Key,
    pub title: String,
    pub path: Vec<String>,
    pub done: bool,
}

#[must_use]
pub fn find_todos(outline: &Outline, query: &str, recent: &HashMap<Key, usize>) -> Vec<Found> {
    let words = query_tokens(query);
    if words.is_empty() {
        return Vec::new();
    }
    let mut found = Vec::new();
    walk_paths(outline, ROOT, &mut Vec::new(), &mut |key, item, path| {
        let title = item.title.to_lowercase();
        let above: Vec<String> = path.iter().map(|title| title.to_lowercase()).collect();
        let in_title = words.iter().filter(|word| title.contains(*word)).count();
        let everywhere = words.iter().all(|word| {
            title.contains(word) || above.iter().any(|ancestor| ancestor.contains(word))
        });
        if everywhere {
            let rank = recent.get(key).copied().unwrap_or(usize::MAX);
            found.push((
                (item.done, Reverse(in_title), rank, found.len()),
                Found {
                    key: key.clone(),
                    title: item.title.clone(),
                    path: path.to_vec(),
                    done: item.done,
                },
            ));
        }
        true
    });
    found.sort_by_key(|(order, _)| *order);
    found.into_iter().map(|(_, found)| found).collect()
}

#[must_use]
pub fn ancestors(outline: &Outline, key: &str) -> Vec<Key> {
    let mut path = Vec::new();
    let mut current = parent_of(outline, key);
    while let Some(parent) = current.filter(|parent| parent != ROOT) {
        current = parent_of(outline, &parent);
        path.insert(0, parent);
    }
    path
}

#[must_use]
pub fn expand_to(outline: &Outline, key: &str) -> Option<Change> {
    let folded: Vec<Key> = ancestors(outline, key)
        .into_iter()
        .filter(|ancestor| outline.item(ancestor).collapsed)
        .collect();
    if folded.is_empty() {
        return None;
    }
    let mut next = outline.clone();
    let ops = folded
        .into_iter()
        .map(|ancestor| {
            next.item_mut(&ancestor).collapsed = false;
            Op::Update {
                key: ancestor,
                completed: None,
                collapsed: Some(false),
            }
        })
        .collect();
    Some(Change {
        outline: next,
        ops,
        focus: None,
    })
}

#[must_use]
pub fn hidden_by_done(outline: &Outline, key: &str) -> bool {
    outline.item(key).done
        || ancestors(outline, key)
            .iter()
            .any(|ancestor| outline.item(ancestor).done)
}

#[must_use]
pub fn move_to(outline: &Outline, key: &str, target: &str) -> Change {
    let parent = parent_of(outline, key).unwrap_or_else(|| panic!("{key} has no parent"));
    let mut next = outline.clone();
    next.detach(&parent, key);
    let index = next.item(target).children.len();
    next.item_mut(target).children.push(key.to_owned());
    settle_move(&mut next, key, target);
    Change {
        outline: next,
        ops: vec![Op::Move {
            key: key.to_owned(),
            parent: target.to_owned(),
            index,
        }],
        focus: None,
    }
}

#[must_use]
pub fn toggle_done(outline: &Outline, key: &str) -> Change {
    let mut next = outline.clone();
    let done = !next.item(key).done;
    if done {
        complete_all(&mut next, key);
    } else {
        reopen_up(&mut next, key);
    }
    Change {
        outline: next,
        ops: vec![Op::Update {
            key: key.to_owned(),
            completed: Some(done),
            collapsed: None,
        }],
        focus: None,
    }
}

#[must_use]
pub fn set_collapsed(outline: &Outline, key: &str, collapsed: bool) -> Option<Change> {
    let item = outline.item(key);
    if item.children.is_empty() || item.collapsed == collapsed {
        return None;
    }
    let mut next = outline.clone();
    next.item_mut(key).collapsed = collapsed;
    Some(Change {
        outline: next,
        ops: vec![Op::Update {
            key: key.to_owned(),
            completed: None,
            collapsed: Some(collapsed),
        }],
        focus: None,
    })
}

fn delete_subtree(outline: &mut Outline, key: &str) -> Vec<Key> {
    let parent = parent_of(outline, key).unwrap_or_else(|| panic!("{key} has no parent"));
    let removed = subtree(outline, key);
    outline.detach(&parent, key);
    for gone in &removed {
        outline.items.remove(gone);
    }
    removed
}

#[must_use]
pub fn remove(outline: &Outline, key: &str) -> Change {
    let mut next = outline.clone();
    let removed = delete_subtree(&mut next, key);
    Change {
        outline: next,
        ops: vec![Op::Delete {
            key: key.to_owned(),
            removed,
        }],
        focus: None,
    }
}

#[must_use]
pub fn merge_into_previous(outline: &Outline, rows: &[Row], key: &str) -> Option<Change> {
    let i = rows.iter().position(|row| row.key == key)?;
    let previous = rows.get(i.checked_sub(1)?)?;
    let item = outline.item(key);
    if !item.children.is_empty() || previous.depth > rows[i].depth {
        return None;
    }
    let target = outline.item(&previous.key);
    let title = format!("{}{}", target.title, item.title);
    if item.done
        || target.done
        || item.comments > 0
        || item.icon.is_some()
        || utf16_len(&title) > MAX_TITLE_LENGTH
    {
        return None;
    }
    let removed = remove(outline, key);
    let mut ops = vec![Op::Title {
        key: previous.key.clone(),
        title: title.clone(),
    }];
    ops.extend(removed.ops);
    Some(Change {
        outline: rename(&removed.outline, &previous.key, &title),
        ops,
        focus: Some(focus(&previous.key, target.title.len())),
    })
}

#[must_use]
pub fn append(outline: &Outline, parent: &str, fresh: &str) -> Change {
    let mut next = outline.clone();
    let index = next.item(parent).children.len();
    next.items.insert(fresh.to_owned(), Item::new(fresh, ""));
    next.item_mut(parent).children.push(fresh.to_owned());
    reopen_up(&mut next, parent);
    Change {
        outline: next,
        ops: vec![Op::Create {
            key: fresh.to_owned(),
            parent: parent.to_owned(),
            index,
            title: String::new(),
        }],
        focus: Some(focus(fresh, 0)),
    }
}

fn apply_op(outline: &mut Outline, op: &Op) {
    match op {
        Op::Create {
            key,
            parent,
            index,
            title,
        } => {
            outline.items.insert(key.clone(), Item::new(key, title));
            outline.insert_child(parent, *index, key);
            reopen_up(outline, parent);
        }
        Op::Title { key, title } => outline.item_mut(key).title.clone_from(title),
        Op::Update {
            key,
            completed,
            collapsed,
        } => {
            match completed {
                Some(true) => complete_all(outline, key),
                Some(false) => reopen_up(outline, key),
                None => {}
            }
            let item = outline.item_mut(key);
            item.collapsed = collapsed.unwrap_or(item.collapsed);
        }
        Op::Icon { key, icon } => outline.item_mut(key).icon.clone_from(icon),
        Op::Move { key, parent, index } => {
            let from = parent_of(outline, key).unwrap_or_else(|| panic!("{key} has no parent"));
            outline.detach(&from, key);
            outline.insert_child(parent, *index, key);
            settle_move(outline, key, parent);
        }
        Op::Delete { key, .. } => {
            delete_subtree(outline, key);
        }
        Op::Restore {
            key,
            parent,
            index,
            items,
        } => {
            for item in items {
                outline.items.insert(item.key.clone(), item.clone());
            }
            outline.insert_child(parent, *index, key);
            settle_move(outline, key, parent);
        }
    }
}

#[must_use]
pub fn apply_ops(outline: &Outline, ops: &[Op]) -> Outline {
    let mut next = outline.clone();
    for op in ops {
        apply_op(&mut next, op);
    }
    next
}

fn inverse(outline: &Outline, op: &Op) -> Vec<Op> {
    match op {
        Op::Create { key, .. } => vec![Op::Delete {
            key: key.clone(),
            removed: vec![key.clone()],
        }],
        Op::Title { key, .. } => vec![Op::Title {
            key: key.clone(),
            title: outline.item(key).title.clone(),
        }],
        Op::Update { key, collapsed, .. } => collapsed
            .map(|_| Op::Update {
                key: key.clone(),
                completed: None,
                collapsed: Some(outline.item(key).collapsed),
            })
            .into_iter()
            .collect(),
        Op::Icon { key, .. } => vec![Op::Icon {
            key: key.clone(),
            icon: outline.item(key).icon.clone(),
        }],
        Op::Move { key, .. } => {
            let parent = parent_of(outline, key).unwrap_or_else(|| panic!("{key} has no parent"));
            vec![Op::Move {
                key: key.clone(),
                index: outline.index_in(&parent, key),
                parent,
            }]
        }
        Op::Delete { key, removed } => {
            let parent = parent_of(outline, key).unwrap_or_else(|| panic!("{key} has no parent"));
            vec![Op::Restore {
                key: key.clone(),
                index: outline.index_in(&parent, key),
                parent,
                items: removed
                    .iter()
                    .map(|key| outline.item(key).clone())
                    .collect(),
            }]
        }
        Op::Restore { key, items, .. } => vec![Op::Delete {
            key: key.clone(),
            removed: items.iter().map(|item| item.key.clone()).collect(),
        }],
    }
}

#[must_use]
pub fn undo_for(outline: &Outline, ops: &[Op]) -> Vec<Op> {
    let mut current = outline.clone();
    let mut steps = Vec::with_capacity(ops.len());
    for op in ops {
        steps.push(inverse(&current, op));
        apply_op(&mut current, op);
    }
    let mut undo: Vec<Op> = steps.into_iter().rev().flatten().collect();
    let restored = apply_ops(&current, &undo);
    undo.extend(restore_done(&restored, outline));
    undo
}

#[must_use]
pub fn same_outline(a: &Outline, b: &Outline) -> bool {
    a.items.len() == b.items.len()
        && a.items.iter().all(|(key, x)| {
            b.items.get(key).is_some_and(|y| {
                x.title == y.title
                    && x.icon == y.icon
                    && x.done == y.done
                    && x.collapsed == y.collapsed
                    && x.children == y.children
            })
        })
}

fn set_done(key: Key, done: bool) -> Op {
    Op::Update {
        key,
        completed: Some(done),
        collapsed: None,
    }
}

fn topmost(outline: &Outline, key: &str, keys: &HashSet<Key>, found: &mut Vec<Key>) {
    for child in &outline.item(key).children {
        if keys.contains(child) {
            found.push(child.clone());
        } else {
            topmost(outline, child, keys, found);
        }
    }
}

fn restore_done(restored: &Outline, before: &Outline) -> Vec<Op> {
    let was_done = |key: &Key| before.get(key).is_some_and(|item| item.done);
    let mut ops: Vec<Op> = subtree(restored, ROOT)
        .into_iter()
        .filter(|key| restored.item(key).done && !was_done(key))
        .map(|key| set_done(key, false))
        .collect();
    let reopened = apply_ops(restored, &ops);
    let missing: HashSet<Key> = subtree(&reopened, ROOT)
        .into_iter()
        .filter(|key| was_done(key) && !reopened.item(key).done)
        .collect();
    let mut found = Vec::new();
    topmost(&reopened, ROOT, &missing, &mut found);
    ops.extend(found.into_iter().map(|key| set_done(key, true)));
    ops
}

#[cfg(test)]
pub(crate) mod fixtures {
    use std::collections::HashSet;

    use super::{Key, Op, Outline, key_for, visible_rows};
    use crate::wire::Todo;

    pub(crate) fn todo(id: u64, title: &str, parent: Option<u64>) -> Todo {
        Todo {
            id,
            parent_id: parent,
            position: 0,
            title: title.to_owned(),
            completed_at: None,
            collapsed: false,
            comment_count: 0,
            icon: None,
        }
    }

    pub(crate) trait Mark {
        fn done(self) -> Self;
        fn folded(self) -> Self;
        fn commented(self, comments: u64) -> Self;
        fn iconed(self, icon: &str) -> Self;
    }

    impl Mark for Todo {
        fn done(self) -> Self {
            Todo {
                completed_at: Some("2026-10-23 09:00:00".to_owned()),
                ..self
            }
        }

        fn folded(self) -> Self {
            Todo {
                collapsed: true,
                ..self
            }
        }

        fn commented(self, comments: u64) -> Self {
            Todo {
                comment_count: comments,
                ..self
            }
        }

        fn iconed(self, icon: &str) -> Self {
            Todo {
                icon: Some(icon.to_owned()),
                ..self
            }
        }
    }

    pub(crate) fn outline_of(todos: &[Todo]) -> Outline {
        Outline::from_todos(todos, key_for)
    }

    pub(crate) fn shown(outline: &Outline, show_done: bool) -> HashSet<Key> {
        visible_rows(outline, show_done)
            .into_iter()
            .map(|row| row.key)
            .collect()
    }

    pub(crate) fn create_op(key: &str, parent: &str, index: usize, title: &str) -> Op {
        Op::Create {
            key: key.to_owned(),
            parent: parent.to_owned(),
            index,
            title: title.to_owned(),
        }
    }

    pub(crate) fn title_op(key: &str, title: &str) -> Op {
        Op::Title {
            key: key.to_owned(),
            title: title.to_owned(),
        }
    }

    pub(crate) fn move_op(key: &str, parent: &str, index: usize) -> Op {
        Op::Move {
            key: key.to_owned(),
            parent: parent.to_owned(),
            index,
        }
    }

    pub(crate) fn update_op(key: &str, completed: Option<bool>, collapsed: Option<bool>) -> Op {
        Op::Update {
            key: key.to_owned(),
            completed,
            collapsed,
        }
    }

    pub(crate) fn icon_op(key: &str, icon: Option<&str>) -> Op {
        Op::Icon {
            key: key.to_owned(),
            icon: icon.map(str::to_owned),
        }
    }

    pub(crate) fn delete_op(key: &str, removed: &[&str]) -> Op {
        Op::Delete {
            key: key.to_owned(),
            removed: removed.iter().map(|&key| key.to_owned()).collect(),
        }
    }
}

#[cfg(test)]
mod tests {
    use std::collections::HashSet;

    use serde_json::{Value, json};

    use super::fixtures::*;
    use super::*;

    fn chain(depth: u64) -> Vec<Todo> {
        (0..depth)
            .map(|i| todo(i + 1, &format!("level {}", i + 1), (i > 0).then_some(i)))
            .collect()
    }

    fn titles(outline: &Outline, parent: &str) -> Value {
        Value::Array(
            outline
                .item(parent)
                .children
                .iter()
                .map(|key| {
                    let item = outline.item(key);
                    if item.children.is_empty() {
                        json!(item.title)
                    } else {
                        json!([item.title, titles(outline, key)])
                    }
                })
                .collect(),
        )
    }

    fn rows(outline: &Outline, show_done: bool) -> Vec<Row> {
        visible_rows(outline, show_done)
    }

    fn row_keys(outline: &Outline, show_done: bool) -> Vec<Key> {
        rows(outline, show_done)
            .into_iter()
            .map(|row| row.key)
            .collect()
    }

    fn sample() -> Outline {
        outline_of(&[
            todo(1, "work", None),
            todo(2, "release", Some(1)),
            todo(3, "write notes", Some(2)),
            todo(4, "expenses", Some(1)),
            todo(5, "home", None),
        ])
    }

    fn all(outline: &Outline) -> HashSet<Key> {
        shown(outline, true)
    }

    fn moving() -> Outline {
        outline_of(&[
            todo(1, "move house", None),
            todo(2, "boxes", Some(1)),
            todo(3, "tape", Some(2)),
            todo(4, "quotes", Some(1)).done(),
            todo(5, "bank", None),
        ])
    }

    fn trip() -> Outline {
        outline_of(&[
            todo(1, "trip", None).done(),
            todo(2, "packing", Some(1)).done(),
            todo(3, "socks", Some(2)).done(),
            todo(4, "tickets", Some(1)).done(),
            todo(5, "passport", None),
        ])
    }

    fn done_keys(outline: &Outline) -> Vec<Key> {
        subtree(outline, ROOT)
            .into_iter()
            .filter(|key| outline.item(key).done)
            .collect()
    }

    fn keys(destinations: Vec<Destination>) -> Vec<Key> {
        destinations.into_iter().map(|d| d.key).collect()
    }

    mod caret_in {
        use super::*;

        #[test]
        fn never_puts_the_caret_inside_an_emoji_so_enter_cannot_split_it_into_two_broken_halves() {
            for inside in 1..4 {
                assert_eq!(caret_in("\u{1F600} party", inside), 4);
            }
            assert_eq!(caret_in("ab", 1), 1);
        }

        #[test]
        fn never_puts_the_caret_between_the_code_points_of_one_visible_character_so_up_down_or_undo_then_enter_cannot_split_a_flag_or_a_voiced_kana()
         {
            assert_eq!(caret_in("\u{1F1EF}\u{1F1F5} trip", 4), 8);
            assert_eq!(caret_in("\u{1F44D}\u{1F3FD}", 4), 8);
            assert_eq!(caret_in("\u{1F469}\u{200D}\u{1F4BB}", 4), 11);
            assert_eq!(caret_in("\u{304B}\u{3099}", 3), 6);
        }

        #[test]
        fn keeps_the_caret_within_the_text_and_treats_a_negative_position_as_the_end() {
            assert_eq!(caret_in("ab", 5), 2);
            assert_eq!(caret_in("ab", END), 2);
        }
    }

    mod from_todos {
        use super::*;

        #[test]
        fn can_reuse_the_keys_of_rows_created_in_this_tab_so_reloading_keeps_their_inputs_and_focus_in_place()
         {
            let outline = Outline::from_todos(
                &[todo(1, "made here", None), todo(2, "child", Some(1))],
                |id| {
                    if id == 1 {
                        "new1".to_owned()
                    } else {
                        key_for(id)
                    }
                },
            );
            assert_eq!(outline.item(ROOT).children, ["new1"]);
            assert_eq!(outline.item("new1").children, ["t2"]);
        }

        #[test]
        fn keeps_each_todos_icon_so_the_row_shows_what_was_chosen_on_any_device() {
            let outline = outline_of(&[
                todo(1, "milk", None).iconed("\u{1F95B}"),
                todo(2, "bread", None),
            ]);
            assert_eq!(outline.item("t1").icon.as_deref(), Some("\u{1F95B}"));
            assert_eq!(outline.item("t2").icon, None);
        }
    }

    mod set_icon {
        use super::*;

        fn milk(icon: Option<&str>) -> Outline {
            let milk = todo(1, "milk", None);
            outline_of(&[match icon {
                Some(icon) => milk.iconed(icon),
                None => milk,
            }])
        }

        #[test]
        fn sets_changes_or_removes_the_icon_as_a_single_change_so_each_is_one_request_and_one_undo_step()
         {
            for (before, after) in [
                (None, Some("\u{1F6D2}")),
                (Some("\u{1F6D2}"), Some("\u{1F95B}")),
                (Some("\u{1F6D2}"), None),
            ] {
                let change = set_icon(&milk(before), "t1", after).unwrap();
                assert_eq!(change.ops, [icon_op("t1", after)]);
                assert_eq!(change.outline, milk(after));
            }
        }

        #[test]
        fn does_nothing_when_the_row_already_has_that_icon_so_picking_it_again_sends_no_request() {
            assert_eq!(
                set_icon(&milk(Some("\u{1F6D2}")), "t1", Some("\u{1F6D2}")),
                None
            );
            assert_eq!(set_icon(&milk(None), "t1", None), None);
        }
    }

    mod deleted_image {
        use super::*;

        fn pets() -> Outline {
            outline_of(&[
                todo(1, "feed Mike", None).iconed("image:a1"),
                todo(2, "brush Mike", Some(1)).iconed("image:a1"),
                todo(3, "walk Pochi", None).iconed("image:b2"),
                todo(4, "milk", None).iconed("\u{1F95B}"),
                todo(5, "bread", None),
            ])
        }

        #[test]
        fn counts_every_row_using_each_icon_so_the_delete_question_says_how_many_todos_lose_it() {
            let uses = icon_uses(&pets());

            assert_eq!(uses.get("image:a1"), Some(&2));
            assert_eq!(uses.get("image:b2"), Some(&1));
            assert_eq!(uses.get("\u{1F95B}"), Some(&1));
            assert_eq!(uses.len(), 3);
        }

        #[test]
        fn takes_a_deleted_image_off_every_row_that_used_it_and_leaves_every_other_icon_alone() {
            let cleared = clear_icon(&pets(), "image:a1");

            assert_eq!(cleared.item("t1").icon, None);
            assert_eq!(cleared.item("t2").icon, None);
            assert_eq!(cleared.item("t3").icon.as_deref(), Some("image:b2"));
            assert_eq!(cleared.item("t4").icon.as_deref(), Some("\u{1F95B}"));
            assert_eq!(cleared.item("t5").icon, None);
            assert_eq!(cleared.item(ROOT).children, pets().item(ROOT).children);
        }
    }

    mod split {
        use super::*;

        #[test]
        fn keeps_the_head_on_the_original_row_and_creates_the_tail_first_so_a_failure_in_between_duplicates_text_instead_of_losing_it()
         {
            let sample = sample();
            let change = split(&sample, "t4", 3, "n1", &all(&sample));
            assert_eq!(
                titles(&change.outline, "t1"),
                json!([["release", ["write notes"]], "exp", "enses"])
            );
            assert_eq!(
                change.ops,
                [create_op("n1", "t1", 2, "enses"), title_op("t4", "exp")]
            );
            assert_eq!(change.focus, Some(focus("n1", 0)));
        }

        #[test]
        fn starts_the_first_child_when_enter_is_pressed_at_the_end_of_an_open_parent_like_workflowy()
         {
            let sample = sample();
            let change = split(&sample, "t2", "release".len(), "n1", &all(&sample));
            assert_eq!(titles(&change.outline, "t2"), json!(["", "write notes"]));
            assert_eq!(change.ops, [create_op("n1", "t2", 0, "")]);
        }

        #[test]
        fn opens_an_empty_row_above_when_enter_is_pressed_at_the_start_leaving_the_cursor_on_the_original_text()
         {
            let sample = sample();
            let change = split(&sample, "t5", 0, "n1", &all(&sample));
            assert_eq!(
                titles(&change.outline, ROOT),
                json!([
                    ["work", [["release", ["write notes"]], "expenses"]],
                    "",
                    "home"
                ])
            );
            assert_eq!(change.ops, [create_op("n1", ROOT, 1, "")]);
            assert_eq!(change.focus, Some(focus("t5", 0)));
        }

        #[test]
        fn adds_a_sibling_at_the_end_of_a_parent_whose_children_are_all_hidden_as_completed_so_enter_acts_as_it_does_on_a_row_without_children()
         {
            let outline = outline_of(&[
                todo(1, "trip", None),
                todo(2, "tickets", Some(1)).done(),
                todo(3, "home", None),
            ]);
            let change = split(&outline, "t1", "trip".len(), "n1", &shown(&outline, false));
            assert_eq!(change.ops, [create_op("n1", ROOT, 1, "")]);
            assert_eq!(
                rows(&change.outline, false),
                [
                    Row {
                        key: "t1".into(),
                        depth: 0,
                        under: false
                    },
                    Row {
                        key: "n1".into(),
                        depth: 0,
                        under: false
                    },
                    Row {
                        key: "t3".into(),
                        depth: 0,
                        under: false
                    },
                ]
            );
        }

        #[test]
        fn starts_the_first_child_when_some_of_the_parents_children_are_on_screen_even_with_others_hidden_so_the_new_row_appears_right_under_it()
         {
            let outline = outline_of(&[
                todo(1, "trip", None),
                todo(2, "tickets", Some(1)).done(),
                todo(3, "passport", Some(1)),
                todo(4, "home", None),
            ]);
            let change = split(&outline, "t1", "trip".len(), "n1", &shown(&outline, false));
            assert_eq!(change.ops, [create_op("n1", "t1", 0, "")]);
        }

        #[test]
        fn leaves_the_comments_with_the_head_of_the_title_since_they_were_written_about_the_row_they_are_under()
         {
            let outline = outline_of(&[todo(1, "book hotel near the station", None).commented(2)]);
            let change = split(&outline, "t1", "book hotel".len(), "n1", &all(&outline));
            assert_eq!(
                [
                    change.outline.item("t1").comments,
                    change.outline.item("n1").comments
                ],
                [2, 0]
            );
        }

        #[test]
        fn keeps_the_icon_on_the_row_that_was_split_so_the_new_row_does_not_look_like_a_copy() {
            let outline = outline_of(&[todo(1, "book hotel", None).iconed("\u{1F3E8}")]);
            for pos in [0, "book".len(), END] {
                let change = split(&outline, "t1", pos, "n1", &all(&outline));
                assert_eq!(
                    [
                        change.outline.item("t1").icon.as_deref(),
                        change.outline.item("n1").icon.as_deref()
                    ],
                    [Some("\u{1F3E8}"), None],
                    "split at {pos}"
                );
                assert!(
                    change.ops.iter().all(|op| !matches!(op, Op::Icon { .. })),
                    "split at {pos}"
                );
            }
        }

        #[test]
        fn splits_at_the_end_of_a_multibyte_title_given_as_end_so_no_character_is_cut_in_half() {
            let outline = outline_of(&[todo(1, "牛乳を買う", None), todo(2, "home", None)]);
            let change = split(&outline, "t1", END, "n1", &all(&outline));
            assert_eq!(change.ops, [create_op("n1", ROOT, 1, "")]);
            let change = split(&outline, "t1", "牛乳".len() + 1, "n1", &all(&outline));
            assert_eq!(
                change.ops,
                [create_op("n1", ROOT, 1, "買う"), title_op("t1", "牛乳を")]
            );
        }
    }

    mod indent_and_outdent {
        use super::*;

        #[test]
        fn nests_a_row_as_the_last_child_of_the_row_above_and_opens_that_row_if_it_was_collapsed() {
            let outline = outline_of(&[
                todo(1, "a", None).folded(),
                todo(2, "a1", Some(1)),
                todo(3, "b", None),
            ]);
            let change = indent(&outline, "t3", &all(&outline)).unwrap();
            assert_eq!(titles(&change.outline, ROOT), json!([["a", ["a1", "b"]]]));
            assert!(!change.outline.item("t1").collapsed);
            assert_eq!(
                change.ops,
                [move_op("t3", "t1", 1), update_op("t1", None, Some(false))]
            );
        }

        #[test]
        fn skips_hidden_completed_rows_so_a_row_never_disappears_into_one_the_user_cannot_see() {
            let outline = outline_of(&[
                todo(1, "visible", None),
                todo(2, "hidden", None).done(),
                todo(3, "row", None),
            ]);
            let change = indent(&outline, "t3", &shown(&outline, false)).unwrap();
            assert_eq!(change.ops, [move_op("t3", "t1", 0)]);
        }

        #[test]
        fn does_nothing_when_the_only_rows_above_are_hidden_as_completed_rather_than_nesting_into_one_nobody_can_see()
         {
            let outline = outline_of(&[todo(1, "hidden", None).done(), todo(2, "row", None)]);
            assert_eq!(indent(&outline, "t2", &shown(&outline, false)), None);
        }

        #[test]
        fn does_nothing_for_the_first_row_in_its_list() {
            let sample = sample();
            assert_eq!(indent(&sample, "t1", &all(&sample)), None);
        }

        #[test]
        fn does_nothing_when_the_row_or_a_row_under_it_would_end_up_deeper_than_the_server_allows_rather_than_making_a_change_that_fails_to_save()
         {
            let parent = 62;
            let mut todos = chain(parent);
            todos.extend([
                todo(100, "a", Some(parent)),
                todo(101, "b", Some(parent)),
                todo(102, "under b", Some(101)),
                todo(103, "c", Some(parent)),
            ]);
            let outline = outline_of(&todos);
            assert_eq!(indent(&outline, "t101", &all(&outline)), None);
            assert_eq!(
                indent(&outline, "t103", &all(&outline)).unwrap().ops,
                [move_op("t103", "t101", 1)]
            );
        }

        #[test]
        fn places_an_outdented_row_right_after_its_old_parent_and_leaves_the_following_siblings_where_they_were()
         {
            let change = outdent(&sample(), "t2").unwrap();
            assert_eq!(
                titles(&change.outline, ROOT),
                json!([["work", ["expenses"]], ["release", ["write notes"]], "home"])
            );
            assert_eq!(change.ops, [move_op("t2", ROOT, 1)]);
        }

        #[test]
        fn does_nothing_for_a_top_level_row_which_has_no_parent_to_move_out_of() {
            assert_eq!(outdent(&sample(), "t1"), None);
        }
    }

    mod move_by {
        use super::*;

        #[test]
        fn sends_the_final_position_among_siblings_which_is_what_the_server_expects() {
            let sample = sample();
            let change = move_by(&sample, "t1", 1, &all(&sample)).unwrap();
            assert_eq!(
                titles(&change.outline, ROOT),
                json!(["home", ["work", [["release", ["write notes"]], "expenses"]]])
            );
            assert_eq!(change.ops, [move_op("t1", ROOT, 1)]);
        }

        #[test]
        fn stops_at_the_ends_of_the_list() {
            let sample = sample();
            assert_eq!(move_by(&sample, "t1", -1, &all(&sample)), None);
            assert_eq!(move_by(&sample, "t5", 1, &all(&sample)), None);
        }

        #[test]
        fn skips_hidden_completed_siblings_so_every_press_visibly_moves_the_row() {
            let outline = outline_of(&[
                todo(1, "A", None),
                todo(2, "Done", None).done(),
                todo(3, "B", None),
            ]);
            let down = move_by(&outline, "t1", 1, &shown(&outline, false)).unwrap();
            assert_eq!(row_keys(&down.outline, false), ["t3", "t1"]);
            assert_eq!(down.ops, [move_op("t1", ROOT, 2)]);
            let up = move_by(&outline, "t3", -1, &shown(&outline, false)).unwrap();
            assert_eq!(row_keys(&up.outline, false), ["t3", "t1"]);
            assert_eq!(up.ops, [move_op("t3", ROOT, 0)]);
        }

        #[test]
        fn does_nothing_when_the_only_siblings_that_way_are_hidden_as_completed_rather_than_making_a_move_nobody_can_see()
         {
            let outline = outline_of(&[todo(1, "A", None), todo(2, "Done", None).done()]);
            assert_eq!(move_by(&outline, "t1", 1, &shown(&outline, false)), None);
        }
    }

    mod move_to {
        use super::*;

        #[test]
        fn puts_the_row_with_its_subtree_at_the_end_of_the_chosen_todos_children_in_a_single_move()
        {
            let change = move_to(&sample(), "t2", "t5");
            assert_eq!(
                titles(&change.outline, ROOT),
                json!([
                    ["work", ["expenses"]],
                    ["home", [["release", ["write notes"]]]]
                ])
            );
            assert_eq!(change.ops, [move_op("t2", "t5", 0)]);
        }

        #[test]
        fn sends_the_final_position_when_the_row_is_moved_to_the_end_of_its_own_parent_which_is_what_the_server_expects()
         {
            let change = move_to(&sample(), "t2", "t1");
            assert_eq!(
                titles(&change.outline, ROOT),
                json!([["work", ["expenses", ["release", ["write notes"]]]], "home"])
            );
            assert_eq!(change.ops, [move_op("t2", "t1", 1)]);
        }

        #[test]
        fn leaves_a_collapsed_todo_closed_so_the_rows_the_user_is_working_among_do_not_jump_around()
        {
            let outline = outline_of(&[
                todo(1, "a", None).folded(),
                todo(2, "a1", Some(1)),
                todo(3, "b", None),
            ]);
            let change = move_to(&outline, "t3", "t1");
            assert!(change.outline.item("t1").collapsed);
            assert_eq!(change.ops, [move_op("t3", "t1", 1)]);
        }
    }

    mod destinations {
        use super::*;

        fn to(key: &str, title: &str, path: &[&str]) -> Destination {
            Destination {
                key: key.to_owned(),
                title: title.to_owned(),
                path: path.iter().map(|&title| title.to_owned()).collect(),
            }
        }

        #[test]
        fn lists_every_other_todo_in_outline_order_with_the_titles_above_it_so_todos_with_the_same_name_can_be_told_apart()
         {
            assert_eq!(
                destinations(&sample(), "t5", true, ""),
                [
                    to("t1", "work", &[]),
                    to("t2", "release", &["work"]),
                    to("t3", "write notes", &["work", "release"]),
                    to("t4", "expenses", &["work"]),
                ]
            );
        }

        #[test]
        fn never_offers_the_row_itself_or_anything_under_it_since_the_server_refuses_to_put_a_todo_inside_itself()
         {
            assert_eq!(keys(destinations(&sample(), "t1", true, "")), ["t5"]);
        }

        #[test]
        fn finds_todos_by_title_regardless_of_case_even_inside_collapsed_ones_that_are_out_of_sight()
         {
            let outline = outline_of(&[
                todo(1, "work", None).folded(),
                todo(2, "Release", Some(1)),
                todo(3, "home", None),
            ]);
            assert_eq!(keys(destinations(&outline, "t3", true, " rel ")), ["t2"]);
        }

        #[test]
        fn leaves_out_completed_todos_and_everything_under_them_while_completed_todos_are_hidden() {
            let outline = outline_of(&[
                todo(1, "old", None).done(),
                todo(2, "inside old", Some(1)),
                todo(3, "open", None),
                todo(4, "row", None),
            ]);
            assert_eq!(keys(destinations(&outline, "t4", false, "")), ["t3"]);
            assert_eq!(
                keys(destinations(&outline, "t4", true, "")),
                ["t1", "t2", "t3"]
            );
        }

        #[test]
        fn leaves_out_todos_that_would_put_the_moved_row_or_a_row_under_it_deeper_than_the_server_allows()
         {
            let depth = 64;
            let mut todos = chain(depth);
            todos.extend([todo(100, "branch", None), todo(101, "leaf", Some(100))]);
            let outline = outline_of(&todos);
            let levels = |count: u64| (1..=count).map(key_for).collect::<Vec<_>>();
            assert_eq!(
                keys(destinations(&outline, "t100", true, "")),
                levels(depth - 2)
            );
            let mut expected = levels(depth - 1);
            expected.push("t100".to_owned());
            assert_eq!(keys(destinations(&outline, "t101", true, "")), expected);
        }

        #[test]
        fn leaves_out_todos_without_a_title_which_could_not_be_told_apart_in_the_list() {
            let outline = outline_of(&[
                todo(1, " ", None),
                todo(2, "under blank", Some(1)),
                todo(3, "row", None),
            ]);
            assert_eq!(
                destinations(&outline, "t3", true, ""),
                [to("t2", "under blank", &[" "])]
            );
        }
    }

    mod find_todos {
        use super::*;

        fn house() -> Outline {
            outline_of(&[
                todo(1, "Home", None).folded(),
                todo(2, "Pets", Some(1)).folded(),
                todo(3, "Mike", Some(2)),
                todo(4, "Vet visit", Some(3)).done(),
                todo(5, "Buy cat food", Some(3)),
                todo(6, "Work", None),
                todo(7, "Pets at the office", Some(6)),
            ])
        }

        fn found(outline: &Outline, query: &str, recent: &[&str]) -> Vec<Key> {
            let recent = recent
                .iter()
                .enumerate()
                .map(|(rank, &key)| (key.to_owned(), rank))
                .collect();
            find_todos(outline, query, &recent)
                .into_iter()
                .map(|found| found.key)
                .collect()
        }

        #[test]
        fn finds_every_todo_including_ones_under_collapsed_parents_and_completed_ones_since_the_point_is_to_reach_what_is_out_of_sight()
         {
            assert_eq!(found(&house(), "vet", &[]), ["t4"]);
            assert_eq!(found(&house(), "CAT", &[]), ["t5"]);
        }

        #[test]
        fn matches_each_word_in_the_title_or_any_parent_so_a_leaf_can_be_found_by_where_it_lives() {
            assert_eq!(found(&house(), "mike food", &[]), ["t5"]);
            assert_eq!(found(&house(), "home vet", &[]), ["t4"]);
            assert_eq!(found(&house(), "office mike", &[]), [] as [Key; 0]);
        }

        #[test]
        fn gives_each_todo_the_titles_above_it_so_todos_with_the_same_name_can_be_told_apart() {
            let found = find_todos(&house(), "vet", &HashMap::new());
            assert_eq!(
                found,
                [Found {
                    key: "t4".to_owned(),
                    title: "Vet visit".to_owned(),
                    path: vec!["Home".to_owned(), "Pets".to_owned(), "Mike".to_owned()],
                    done: true,
                }]
            );
        }

        #[test]
        fn puts_open_todos_before_completed_ones_because_unfinished_work_is_what_is_usually_looked_for()
         {
            let outline = outline_of(&[todo(1, "pay rent", None).done(), todo(2, "pay tax", None)]);
            assert_eq!(found(&outline, "pay", &["t1"]), ["t2", "t1"]);
        }

        #[test]
        fn puts_todos_named_by_more_of_the_words_first_so_a_parents_name_does_not_bury_the_todo_itself()
         {
            assert_eq!(found(&house(), "pets", &[]), ["t2", "t7", "t3", "t5", "t4"]);
        }

        #[test]
        fn then_puts_recently_touched_todos_first_in_the_order_of_the_recent_work_list_and_the_rest_in_outline_order()
         {
            let outline = outline_of(&[
                todo(1, "call mom", None),
                todo(2, "call dentist", None),
                todo(3, "call bank", None),
                todo(4, "call plumber", None),
            ]);
            assert_eq!(
                found(&outline, "call", &["t3", "t2"]),
                ["t3", "t2", "t1", "t4"]
            );
        }

        #[test]
        fn finds_nothing_for_a_blank_query_because_the_dialog_shows_recent_work_then() {
            assert_eq!(found(&house(), "  ", &[]), [] as [Key; 0]);
        }
    }

    mod jump_reveal {
        use super::*;

        fn house() -> Outline {
            outline_of(&[
                todo(1, "Home", None).folded(),
                todo(2, "Pets", Some(1)),
                todo(3, "Mike", Some(2)).folded(),
                todo(4, "Vet visit", Some(3)),
                todo(5, "Work", None).folded(),
                todo(6, "Report", Some(5)),
            ])
        }

        #[test]
        fn lists_the_ancestors_from_the_top_so_the_trail_reads_like_the_outline() {
            assert_eq!(ancestors(&house(), "t4"), ["t1", "t2", "t3"]);
            assert_eq!(ancestors(&house(), "t1"), [] as [Key; 0]);
        }

        #[test]
        fn expands_only_the_collapsed_ancestors_with_the_same_update_a_manual_expand_sends_so_it_syncs()
         {
            let change = expand_to(&house(), "t4").unwrap();
            assert_eq!(
                change.ops,
                [
                    update_op("t1", None, Some(false)),
                    update_op("t3", None, Some(false)),
                ]
            );
            assert_eq!(
                row_keys(&change.outline, true),
                ["t1", "t2", "t3", "t4", "t5"]
            );
        }

        #[test]
        fn expanding_is_undone_in_one_step_that_folds_every_opened_parent_again() {
            let before = house();
            let change = expand_to(&before, "t4").unwrap();
            let undone = apply_ops(&change.outline, &undo_for(&before, &change.ops));
            assert!(same_outline(&undone, &before));
        }

        #[test]
        fn changes_nothing_when_the_todo_is_already_in_sight() {
            assert_eq!(expand_to(&house(), "t5"), None);
            let opened = expand_to(&house(), "t4").unwrap().outline;
            assert_eq!(expand_to(&opened, "t4"), None);
        }

        #[test]
        fn a_todo_is_hidden_by_completion_when_it_or_any_parent_is_completed_so_show_completed_is_turned_on_only_then()
         {
            let outline = outline_of(&[
                todo(1, "trip", None).done(),
                todo(2, "socks", Some(1)).done(),
                todo(3, "home", None),
                todo(4, "rent", Some(3)),
            ]);
            assert!(hidden_by_done(&outline, "t2"));
            assert!(hidden_by_done(&outline, "t1"));
            assert!(!hidden_by_done(&outline, "t4"));
        }
    }

    mod merge_into_previous {
        use super::*;

        fn merge(outline: &Outline, key: &str) -> Option<Change> {
            merge_into_previous(outline, &rows(outline, true), key)
        }

        #[test]
        fn joins_a_row_onto_the_one_above_and_removes_it_leaving_the_cursor_at_the_seam() {
            let outline = outline_of(&[todo(1, "buy ", None), todo(2, "milk", None)]);
            let change = merge(&outline, "t2").unwrap();
            assert_eq!(titles(&change.outline, ROOT), json!(["buy milk"]));
            assert_eq!(
                change.ops,
                [title_op("t1", "buy milk"), delete_op("t2", &["t2"])]
            );
            assert_eq!(change.focus, Some(focus("t1", 4)));
        }

        #[test]
        fn puts_the_cursor_at_the_seam_after_a_multibyte_title_so_the_next_keystroke_lands_between_the_joined_texts()
         {
            let outline = outline_of(&[todo(1, "牛乳", None), todo(2, "を買う", None)]);
            let change = merge(&outline, "t2").unwrap();
            assert_eq!(change.focus, Some(focus("t1", "牛乳".len())));
        }

        #[test]
        fn refuses_when_the_row_above_sits_deeper_so_text_never_jumps_into_another_branch() {
            assert_eq!(merge(&sample(), "t5"), None);
        }

        #[test]
        fn refuses_when_the_row_has_children_so_backspace_never_deletes_a_subtree_by_accident() {
            assert_eq!(merge(&sample(), "t2"), None);
        }

        #[test]
        fn refuses_when_a_completed_row_is_involved_so_merging_never_silently_changes_what_is_done()
        {
            let into_done = outline_of(&[todo(1, "done", None).done(), todo(2, "open", None)]);
            assert_eq!(merge(&into_done, "t2"), None);
            let done_into_open = outline_of(&[todo(1, "open", None), todo(2, "done", None).done()]);
            assert_eq!(merge(&done_into_open, "t2"), None);
        }

        #[test]
        fn refuses_when_the_row_has_comments_so_backspace_never_throws_away_the_log_kept_on_it() {
            let outline = outline_of(&[todo(1, "buy ", None), todo(2, "milk", None).commented(1)]);
            assert_eq!(merge(&outline, "t2"), None);
        }

        #[test]
        fn refuses_when_the_row_has_an_icon_so_backspace_never_throws_away_the_icon_chosen_for_it()
        {
            let outline = outline_of(&[
                todo(1, "buy ", None),
                todo(2, "milk", None).iconed("\u{1F95B}"),
            ]);
            assert_eq!(merge(&outline, "t2"), None);
        }

        #[test]
        fn refuses_a_row_with_a_typed_icon_it_cannot_draw_since_it_still_has_an_icon_to_lose() {
            let outline = outline_of(&[
                todo(1, "buy ", None),
                todo(2, "milk", None).iconed("line:cart:green"),
            ]);
            assert_eq!(merge(&outline, "t2"), None);
        }

        #[test]
        fn keeps_the_upper_rows_own_icon_when_a_row_without_one_is_joined_onto_it() {
            let outline = outline_of(&[
                todo(1, "buy ", None).iconed("\u{1F6D2}"),
                todo(2, "milk", None),
            ]);
            let change = merge(&outline, "t2").unwrap();
            assert_eq!(change.outline.item("t1").icon.as_deref(), Some("\u{1F6D2}"));
            assert!(change.ops.iter().all(|op| !matches!(op, Op::Icon { .. })));
        }

        #[test]
        fn refuses_when_the_joined_title_would_be_longer_than_the_server_accepts() {
            let outline = outline_of(&[
                todo(1, &"x".repeat(1950), None),
                todo(2, &"y".repeat(51), None),
            ]);
            assert_eq!(merge(&outline, "t2"), None);
        }

        #[test]
        fn counts_the_joined_title_in_utf16_units_as_the_server_does_so_a_title_it_would_accept_is_not_refused()
         {
            let outline = outline_of(&[todo(1, &"あ".repeat(1999), None), todo(2, "い", None)]);
            assert!(merge(&outline, "t2").is_some());
        }

        #[test]
        fn refuses_an_emoji_title_that_fits_in_characters_but_not_in_the_utf16_units_the_server_counts()
         {
            let outline =
                outline_of(&[todo(1, &"\u{1F600}".repeat(1000), None), todo(2, "a", None)]);
            assert_eq!(merge(&outline, "t2"), None);
        }
    }

    mod remove {
        use super::*;

        #[test]
        fn deletes_the_whole_subtree_in_one_request_and_lists_every_removed_row_so_their_pending_edits_can_be_dropped()
         {
            let change = remove(&sample(), "t1");
            assert_eq!(titles(&change.outline, ROOT), json!(["home"]));
            assert_eq!(change.ops, [delete_op("t1", &["t1", "t2", "t3", "t4"])]);
        }
    }

    mod completion {
        use super::*;

        #[test]
        fn completing_a_todo_completes_every_open_todo_under_it_at_any_depth_in_the_single_request_the_server_cascades()
         {
            let change = toggle_done(&moving(), "t1");
            assert_eq!(done_keys(&change.outline), ["t1", "t2", "t3", "t4"]);
            assert_eq!(change.ops, [update_op("t1", Some(true), None)]);
        }

        #[test]
        fn reopening_a_todo_reopens_every_done_todo_above_it_but_leaves_the_todos_under_it_done_so_no_done_todo_has_open_work_under_it()
         {
            let change = toggle_done(&trip(), "t2");
            assert_eq!(done_keys(&change.outline), ["t3", "t4"]);
            assert_eq!(change.ops, [update_op("t2", Some(false), None)]);
        }

        #[test]
        fn adding_a_todo_under_a_done_one_reopens_it_and_every_done_todo_above_it_as_the_server_does()
         {
            let trip = trip();
            let change = split(&trip, "t3", END, "n1", &all(&trip));
            assert_eq!(change.ops, [create_op("n1", "t2", 1, "")]);
            assert_eq!(done_keys(&change.outline), ["t3", "t4"]);
        }

        #[test]
        fn nesting_an_open_todo_under_a_done_one_reopens_it_as_the_server_does() {
            let trip = trip();
            let change = indent(&trip, "t5", &all(&trip)).unwrap();
            assert_eq!(change.ops, [move_op("t5", "t1", 2)]);
            assert_eq!(done_keys(&change.outline), ["t2", "t3", "t4"]);
        }

        #[test]
        fn moving_an_open_todo_deep_into_a_done_one_reopens_the_destination_and_every_done_todo_above_it()
         {
            let change = move_to(&trip(), "t5", "t3");
            assert_eq!(done_keys(&change.outline), ["t4"]);
        }

        #[test]
        fn moving_a_todo_with_nothing_open_under_it_into_a_done_one_leaves_the_destination_done() {
            let outline = outline_of(&[
                todo(1, "archive", None).done(),
                todo(2, "receipts", None).done(),
                todo(3, "2025", Some(2)).done(),
            ]);
            let change = move_to(&outline, "t2", "t1");
            assert_eq!(done_keys(&change.outline), ["t1", "t2", "t3"]);
        }
    }

    mod undo_for {
        use super::*;

        fn edits() -> Vec<(&'static str, Outline, Change)> {
            let sample = sample();
            let folded = outline_of(&[
                todo(1, "trip", None),
                todo(2, "packing", None).folded(),
                todo(3, "socks", Some(2)),
                todo(4, "passport", None),
            ]);
            let pair = outline_of(&[todo(1, "buy ", None), todo(2, "milk", None)]);
            let iconed = outline_of(&[
                todo(1, "milk", None).iconed("\u{1F95B}"),
                todo(2, "bread", None),
            ]);
            let shown = all(&sample);
            let moving = moving();
            let trip = trip();
            vec![
                (
                    "split",
                    sample.clone(),
                    split(&sample, "t4", 3, "n1", &shown),
                ),
                (
                    "split into children",
                    sample.clone(),
                    split(&sample, "t2", "release".len(), "n1", &shown),
                ),
                (
                    "insert above",
                    sample.clone(),
                    split(&sample, "t5", 0, "n1", &shown),
                ),
                ("append", sample.clone(), append(&sample, ROOT, "n1")),
                (
                    "indent into a collapsed row",
                    folded.clone(),
                    indent(&folded, "t4", &all(&folded)).unwrap(),
                ),
                ("outdent", sample.clone(), outdent(&sample, "t3").unwrap()),
                (
                    "move up",
                    sample.clone(),
                    move_by(&sample, "t4", -1, &shown).unwrap(),
                ),
                (
                    "move to another branch",
                    sample.clone(),
                    move_to(&sample, "t5", "t2"),
                ),
                (
                    "move to the end of its own parent",
                    sample.clone(),
                    move_to(&sample, "t2", "t1"),
                ),
                ("complete", sample.clone(), toggle_done(&sample, "t3")),
                (
                    "collapse",
                    sample.clone(),
                    set_collapsed(&sample, "t1", true).unwrap(),
                ),
                ("delete a subtree", sample.clone(), remove(&sample, "t1")),
                (
                    "complete a todo with open and done todos under it",
                    moving.clone(),
                    toggle_done(&moving, "t1"),
                ),
                (
                    "reopen a todo inside a done one",
                    trip.clone(),
                    toggle_done(&trip, "t3"),
                ),
                (
                    "add under a done todo",
                    trip.clone(),
                    split(&trip, "t1", END, "n1", &all(&trip)),
                ),
                (
                    "delete inside a done todo",
                    trip.clone(),
                    remove(&trip, "t3"),
                ),
                (
                    "delete a done todo with everything under it",
                    trip.clone(),
                    remove(&trip, "t2"),
                ),
                (
                    "indent under a done sibling",
                    trip.clone(),
                    indent(&trip, "t5", &all(&trip)).unwrap(),
                ),
                (
                    "move deep into a done todo",
                    trip.clone(),
                    move_to(&trip, "t5", "t3"),
                ),
                (
                    "merge",
                    pair.clone(),
                    merge_into_previous(&pair, &rows(&pair, true), "t2").unwrap(),
                ),
                (
                    "set an icon",
                    iconed.clone(),
                    set_icon(&iconed, "t2", Some("\u{1F35E}")).unwrap(),
                ),
                (
                    "change an icon",
                    iconed.clone(),
                    set_icon(&iconed, "t1", Some("\u{1F6D2}")).unwrap(),
                ),
                (
                    "remove an icon",
                    iconed.clone(),
                    set_icon(&iconed, "t1", None).unwrap(),
                ),
                (
                    "delete a row with an icon",
                    iconed.clone(),
                    remove(&iconed, "t1"),
                ),
            ]
        }

        #[test]
        fn replays_each_edits_changes_into_the_outline_the_editor_shows_so_undo_starts_from_what_is_on_screen()
         {
            for (name, before, change) in edits() {
                assert_eq!(apply_ops(&before, &change.ops), change.outline, "{name}");
            }
        }

        #[test]
        fn takes_every_edit_back_to_exactly_the_outline_before_it_so_cmd_z_never_leaves_a_row_in_a_different_place()
         {
            for (name, before, change) in edits() {
                assert_eq!(
                    apply_ops(&change.outline, &undo_for(&before, &change.ops)),
                    before,
                    "{name}"
                );
            }
        }

        #[test]
        fn restores_a_deleted_subtree_in_one_step_under_the_same_keys_and_place_so_the_server_can_bring_back_the_same_todos_with_their_comments()
         {
            let outline = outline_of(&[
                todo(1, "home", None),
                todo(2, "trip", None).folded(),
                todo(3, "packing", Some(2)).commented(2),
                todo(4, "socks", Some(3)).done(),
            ]);
            let removed = remove(&outline, "t2");

            let undo = undo_for(&outline, &removed.ops);

            assert_eq!(
                undo,
                [Op::Restore {
                    key: "t2".to_owned(),
                    parent: ROOT.to_owned(),
                    index: 1,
                    items: vec![
                        outline.item("t2").clone(),
                        outline.item("t3").clone(),
                        outline.item("t4").clone(),
                    ],
                }]
            );
            assert_eq!(apply_ops(&removed.outline, &undo), outline);
        }

        #[test]
        fn undoes_a_join_by_restoring_the_joined_row_and_its_old_title_so_backspace_at_the_start_of_a_row_can_be_taken_back()
         {
            let outline = outline_of(&[todo(1, "buy ", None), todo(2, "milk", None)]);
            let joined = merge_into_previous(&outline, &rows(&outline, true), "t2").unwrap();

            let undo = undo_for(&outline, &joined.ops);

            assert_eq!(
                undo,
                [
                    Op::Restore {
                        key: "t2".to_owned(),
                        parent: ROOT.to_owned(),
                        index: 1,
                        items: vec![outline.item("t2").clone()],
                    },
                    title_op("t1", "buy "),
                ]
            );
            assert_eq!(apply_ops(&joined.outline, &undo), outline);
        }

        #[test]
        fn undoes_an_icon_change_by_sending_the_previous_value_even_when_there_was_none_so_cmd_z_also_takes_a_new_icon_off()
         {
            let outline = outline_of(&[
                todo(1, "milk", None).iconed("\u{1F95B}"),
                todo(2, "bread", None),
            ]);
            let changed = set_icon(&outline, "t1", Some("\u{1F6D2}")).unwrap();
            let added = set_icon(&outline, "t2", Some("\u{1F35E}")).unwrap();

            assert_eq!(
                undo_for(&outline, &changed.ops),
                [icon_op("t1", Some("\u{1F95B}"))]
            );
            assert_eq!(undo_for(&outline, &added.ops), [icon_op("t2", None)]);
        }

        #[test]
        fn brings_a_deleted_row_back_with_its_icon_so_undoing_a_delete_restores_the_row_as_it_looked()
         {
            let outline = outline_of(&[
                todo(1, "home", None),
                todo(2, "milk", Some(1)).iconed("\u{1F95B}"),
            ]);
            let removed = remove(&outline, "t1");

            let restored = apply_ops(&removed.outline, &undo_for(&outline, &removed.ops));

            assert_eq!(restored.item("t2").icon.as_deref(), Some("\u{1F95B}"));
        }

        #[test]
        fn deletes_a_restored_subtree_again_when_the_restore_itself_is_taken_back() {
            let outline = sample();
            let removed = remove(&outline, "t2");
            let undo = undo_for(&outline, &removed.ops);

            assert_eq!(
                undo_for(&removed.outline, &undo),
                [delete_op("t2", &["t2", "t3"])]
            );
        }
    }

    mod undo_completion {
        use super::*;

        #[test]
        fn undoing_a_completion_reopens_only_the_todos_it_completed_so_one_that_was_done_before_stays_done()
         {
            let moving = moving();
            let change = toggle_done(&moving, "t1");
            assert_eq!(
                undo_for(&moving, &change.ops),
                [
                    update_op("t1", Some(false), None),
                    update_op("t2", Some(false), None),
                    update_op("t3", Some(false), None),
                ]
            );
        }

        #[test]
        fn undoing_a_reopen_completes_the_topmost_todo_it_reopened_again_and_lets_the_cascade_restore_the_rest()
         {
            let trip = trip();
            let change = toggle_done(&trip, "t3");
            assert_eq!(
                undo_for(&trip, &change.ops),
                [update_op("t1", Some(true), None)]
            );
        }

        #[test]
        fn undoing_an_add_under_a_done_todo_deletes_the_new_todo_before_completing_the_parent_again_so_the_servers_cascade_never_completes_it_first()
         {
            let trip = trip();
            let change = split(&trip, "t1", END, "n1", &all(&trip));
            assert_eq!(
                undo_for(&trip, &change.ops),
                [delete_op("n1", &["n1"]), update_op("t1", Some(true), None)]
            );
        }

        #[test]
        fn undoing_a_delete_inside_a_done_todo_restores_it_done_so_nothing_above_it_is_reopened_and_completed_again()
         {
            let trip = trip();
            assert_eq!(
                undo_for(&trip, &remove(&trip, "t3").ops),
                [Op::Restore {
                    key: "t3".to_owned(),
                    parent: "t2".to_owned(),
                    index: 0,
                    items: vec![trip.item("t3").clone()],
                }]
            );
        }

        #[test]
        fn undoing_an_indent_under_a_done_sibling_moves_the_row_back_before_completing_the_sibling_again()
         {
            let trip = trip();
            let change = indent(&trip, "t5", &all(&trip)).unwrap();
            assert_eq!(
                undo_for(&trip, &change.ops),
                [move_op("t5", ROOT, 1), update_op("t1", Some(true), None)]
            );
        }
    }

    mod visible_rows {
        use super::*;

        fn outline() -> Outline {
            outline_of(&[
                todo(1, "project", None).done(),
                todo(2, "step", Some(1)),
                todo(3, "folded", None).folded(),
                todo(4, "inside fold", Some(3)),
            ])
        }

        #[test]
        fn greys_the_rows_under_a_completed_row_without_marking_them_done_themselves() {
            let under: Vec<(Key, bool)> = rows(&outline(), true)
                .into_iter()
                .map(|row| (row.key, row.under))
                .collect();
            assert_eq!(
                under,
                [
                    ("t1".to_owned(), false),
                    ("t2".to_owned(), true),
                    ("t3".to_owned(), false)
                ]
            );
        }

        #[test]
        fn hides_a_completed_row_together_with_its_subtree_when_completed_rows_are_hidden() {
            assert_eq!(row_keys(&outline(), false), ["t3"]);
        }
    }

    mod search {
        use super::*;

        fn outline() -> Outline {
            outline_of(&[
                todo(1, "Trip to Kyoto", None),
                todo(2, "book hotel", Some(1)),
                todo(3, "trip insurance", Some(1)).done(),
                todo(4, "groceries", None).folded(),
                todo(5, "trip snacks", Some(4)),
                todo(6, "dentist", None),
                todo(7, "pack for the TRIP", None),
            ])
        }

        fn keys(keys: &[&str]) -> Vec<Key> {
            keys.iter().map(|&key| key.to_owned()).collect()
        }

        #[test]
        fn marks_the_rows_on_screen_whose_titles_contain_the_words_whatever_their_case_in_the_order_they_appear()
         {
            let outline = outline();
            let rows = rows(&outline, false);
            assert_eq!(search_hits(&outline, &rows, " trip "), ["t1", "t7"]);
        }

        #[test]
        fn leaves_out_matches_inside_collapsed_rows_and_hidden_completed_rows_so_every_match_is_a_row_the_user_can_see()
         {
            let outline = outline();
            assert_eq!(
                search_hits(&outline, &rows(&outline, false), "trip"),
                ["t1", "t7"]
            );
            assert_eq!(
                search_hits(&outline, &rows(&outline, true), "trip"),
                ["t1", "t3", "t7"]
            );
        }

        #[test]
        fn marks_nothing_while_the_words_are_blank_so_opening_the_search_leaves_the_outline_as_it_was()
         {
            let outline = outline();
            let rows = rows(&outline, false);
            assert_eq!(search_hits(&outline, &rows, "  "), [] as [Key; 0]);
        }

        #[test]
        fn steps_to_the_next_match_below_and_wraps_around_to_the_first_after_the_last() {
            let rows = rows(&outline(), false);
            let hits = keys(&["t1", "t6", "t7"]);
            assert_eq!(next_hit(&rows, &hits, Some("t1"), 1).as_deref(), Some("t6"));
            assert_eq!(next_hit(&rows, &hits, Some("t7"), 1).as_deref(), Some("t1"));
        }

        #[test]
        fn steps_to_the_previous_match_above_and_wraps_around_to_the_last_before_the_first() {
            let rows = rows(&outline(), false);
            let hits = keys(&["t1", "t6", "t7"]);
            assert_eq!(
                next_hit(&rows, &hits, Some("t6"), -1).as_deref(),
                Some("t1")
            );
            assert_eq!(
                next_hit(&rows, &hits, Some("t1"), -1).as_deref(),
                Some("t7")
            );
        }

        #[test]
        fn goes_on_from_the_row_of_the_current_match_after_it_stops_matching_so_editing_it_does_not_send_the_user_back_to_the_top()
         {
            let rows = rows(&outline(), false);
            let hits = keys(&["t1", "t7"]);
            assert_eq!(next_hit(&rows, &hits, Some("t6"), 1).as_deref(), Some("t7"));
            assert_eq!(
                next_hit(&rows, &hits, Some("t6"), -1).as_deref(),
                Some("t1")
            );
        }

        #[test]
        fn starts_from_the_first_match_or_the_last_when_going_back_when_there_is_no_current_match_on_screen()
         {
            let rows = rows(&outline(), false);
            let hits = keys(&["t1", "t7"]);
            assert_eq!(next_hit(&rows, &hits, None, 1).as_deref(), Some("t1"));
            assert_eq!(
                next_hit(&rows, &hits, Some("t5"), -1).as_deref(),
                Some("t7")
            );
            assert_eq!(next_hit(&rows, &[], None, 1), None);
        }
    }

    mod guides {
        use super::*;

        fn outline() -> Outline {
            outline_of(&[
                todo(1, "moving", None),
                todo(2, "boxes", Some(1)),
                todo(3, "quotes", Some(2)),
                todo(4, "address", Some(1)),
                todo(5, "bank", Some(4)),
                todo(6, "tax", None),
                todo(7, "done step", Some(6)).done(),
            ])
        }

        fn guide(through: &[bool], stem: bool) -> Guide {
            Guide {
                through: through.to_vec(),
                stem,
            }
        }

        #[test]
        fn each_line_runs_from_a_parents_bullet_down_to_its_last_child_and_no_further() {
            let rows = visible_rows(&outline(), true);
            assert_eq!(
                guides(&rows),
                [
                    guide(&[], true),
                    guide(&[true], true),
                    guide(&[true, false], false),
                    guide(&[false], true),
                    guide(&[false, false], false),
                    guide(&[], true),
                    guide(&[false], false),
                ]
            );
        }

        #[test]
        fn a_parent_whose_children_are_all_hidden_gets_no_stem_so_no_line_leads_to_nothing() {
            let rows = visible_rows(&outline(), false);
            let stems: Vec<(Key, bool)> = rows
                .iter()
                .zip(guides(&rows))
                .map(|(row, guide)| (row.key.clone(), guide.stem))
                .collect();
            assert_eq!(
                stems,
                [
                    ("t1".to_owned(), true),
                    ("t2".to_owned(), true),
                    ("t3".to_owned(), false),
                    ("t4".to_owned(), true),
                    ("t5".to_owned(), false),
                    ("t6".to_owned(), false),
                ]
            );
        }
    }
}
