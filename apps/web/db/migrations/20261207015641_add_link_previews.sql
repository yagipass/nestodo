CREATE TABLE `link_previews` (
	`comment_id` integer PRIMARY KEY NOT NULL,
	`user_id` text NOT NULL,
	`url` text NOT NULL,
	`title` text,
	`image_id` text,
	`failed` integer NOT NULL,
	`fetched_at` text NOT NULL
);
--> statement-breakpoint
CREATE UNIQUE INDEX `link_previews_image_id_idx` ON `link_previews` (`image_id`);