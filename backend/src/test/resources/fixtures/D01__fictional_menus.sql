-- Optional fictional menu fixture. Execute in one transaction in the local environment.
LOCK TABLE dining_menu, dining_permanent_menu IN SHARE ROW EXCLUSIVE MODE;
DO $$
DECLARE coral uuid; harbor uuid; voyage uuid; start_day date; end_day date; today date;
 actor uuid; item record; menu uuid; section jsonb; dish jsonb; prepared jsonb; sections jsonb;
 origin timestamptz; session uuid; dish_id text;
BEGIN
 IF EXISTS(SELECT 1 FROM dining_menu) OR EXISTS(SELECT 1 FROM dining_permanent_menu) THEN
  RAISE EXCEPTION 'Menus already exist';
 END IF;
 SELECT id INTO coral FROM restaurant WHERE lower(name)='fictional coral dining';
 SELECT id INTO harbor FROM restaurant WHERE lower(name)='fictional harbor grill';
 IF coral IS NULL OR harbor IS NULL OR (SELECT count(*) FROM voyage_voyage WHERE status='ACTIVE')<>1 THEN
  RAISE EXCEPTION 'Load the fictional voyage and restaurants first';
 END IF;
 SELECT id,start_date,end_date,(clock_timestamp() AT TIME ZONE ship_timezone)::date,
   (start_date-1)::timestamp AT TIME ZONE ship_timezone INTO voyage,start_day,end_day,today,origin
 FROM voyage_voyage WHERE status='ACTIVE';
 SELECT id INTO actor FROM staff_account WHERE state='ACTIVE' AND current_identity_id IS NOT NULL ORDER BY id LIMIT 1;
 IF actor IS NULL THEN RAISE EXCEPTION 'Load fictional staff first'; END IF;
 prepared := '{"sections": [{"name": "From the kitchen", "meals": null, "dishes": [{"name": "Seasonal fruit bowl", "description": "Freshly prepared seasonal fruit bowl."}, {"name": "Butter croissant", "description": "Freshly prepared butter croissant."}, {"name": "Greek yoghurt with honey", "description": "Freshly prepared greek yoghurt with honey."}]}]}'::jsonb;
 sections := '[]'::jsonb;
 FOR section IN SELECT value FROM jsonb_array_elements(prepared->'sections') LOOP
  prepared := '[]'::jsonb;
  FOR dish IN SELECT value FROM jsonb_array_elements(section->'dishes') LOOP
   prepared := prepared || jsonb_build_array(dish || jsonb_build_object('id',uuidv7()));
  END LOOP;
  sections := sections || jsonb_build_array((section-'meals') || jsonb_build_object('id',uuidv7(),'dishes',prepared));
 END LOOP;
 INSERT INTO dining_menu(restaurant_id,name,meal_period,format,content,note,updated_by)
 VALUES(coral,'Continental breakfast','BREAKFAST','DISHES',jsonb_build_object('sections',sections),NULL,actor);
 prepared := '{"sections": [{"name": "From the kitchen", "meals": null, "dishes": [{"name": "Scrambled eggs", "description": "Freshly prepared scrambled eggs."}, {"name": "Grilled tomato", "description": "Freshly prepared grilled tomato."}, {"name": "Chicken sausage", "description": "Freshly prepared chicken sausage."}, {"name": "Sourdough toast", "description": "Freshly prepared sourdough toast."}]}]}'::jsonb;
 sections := '[]'::jsonb;
 FOR section IN SELECT value FROM jsonb_array_elements(prepared->'sections') LOOP
  prepared := '[]'::jsonb;
  FOR dish IN SELECT value FROM jsonb_array_elements(section->'dishes') LOOP
   prepared := prepared || jsonb_build_array(dish || jsonb_build_object('id',uuidv7()));
  END LOOP;
  sections := sections || jsonb_build_array((section-'meals') || jsonb_build_object('id',uuidv7(),'dishes',prepared));
 END LOOP;
 INSERT INTO dining_menu(restaurant_id,name,meal_period,format,content,note,updated_by)
 VALUES(coral,'Full breakfast','BREAKFAST','DISHES',jsonb_build_object('sections',sections),NULL,actor);
 prepared := '{"sections": [{"name": "From the kitchen", "meals": null, "dishes": [{"name": "Spinach omelette", "description": "Freshly prepared spinach omelette."}, {"name": "Cinnamon French toast", "description": "Freshly prepared cinnamon french toast."}, {"name": "Roasted breakfast potatoes", "description": "Freshly prepared roasted breakfast potatoes."}]}]}'::jsonb;
 sections := '[]'::jsonb;
 FOR section IN SELECT value FROM jsonb_array_elements(prepared->'sections') LOOP
  prepared := '[]'::jsonb;
  FOR dish IN SELECT value FROM jsonb_array_elements(section->'dishes') LOOP
   prepared := prepared || jsonb_build_array(dish || jsonb_build_object('id',uuidv7()));
  END LOOP;
  sections := sections || jsonb_build_array((section-'meals') || jsonb_build_object('id',uuidv7(),'dishes',prepared));
 END LOOP;
 INSERT INTO dining_menu(restaurant_id,name,meal_period,format,content,note,updated_by)
 VALUES(coral,'Holiday brunch','BREAKFAST','DISHES',jsonb_build_object('sections',sections),NULL,actor);
 prepared := '{"sections": [{"name": "From the kitchen", "meals": null, "dishes": [{"name": "Roasted tomato soup", "description": "Freshly prepared roasted tomato soup."}, {"name": "Garden vegetable quiche", "description": "Freshly prepared garden vegetable quiche."}, {"name": "Lemon tart", "description": "Freshly prepared lemon tart."}]}]}'::jsonb;
 sections := '[]'::jsonb;
 FOR section IN SELECT value FROM jsonb_array_elements(prepared->'sections') LOOP
  prepared := '[]'::jsonb;
  FOR dish IN SELECT value FROM jsonb_array_elements(section->'dishes') LOOP
   prepared := prepared || jsonb_build_array(dish || jsonb_build_object('id',uuidv7()));
  END LOOP;
  sections := sections || jsonb_build_array((section-'meals') || jsonb_build_object('id',uuidv7(),'dishes',prepared));
 END LOOP;
 INSERT INTO dining_menu(restaurant_id,name,meal_period,format,content,note,updated_by)
 VALUES(coral,'Garden lunch','LUNCH','DISHES',jsonb_build_object('sections',sections),NULL,actor);
 prepared := '{"sections": [{"name": "From the kitchen", "meals": null, "dishes": [{"name": "Penne with basil pesto", "description": "Freshly prepared penne with basil pesto."}, {"name": "Herb grilled chicken", "description": "Freshly prepared herb grilled chicken."}, {"name": "Charred courgettes", "description": "Freshly prepared charred courgettes."}]}]}'::jsonb;
 sections := '[]'::jsonb;
 FOR section IN SELECT value FROM jsonb_array_elements(prepared->'sections') LOOP
  prepared := '[]'::jsonb;
  FOR dish IN SELECT value FROM jsonb_array_elements(section->'dishes') LOOP
   prepared := prepared || jsonb_build_array(dish || jsonb_build_object('id',uuidv7()));
  END LOOP;
  sections := sections || jsonb_build_array((section-'meals') || jsonb_build_object('id',uuidv7(),'dishes',prepared));
 END LOOP;
 INSERT INTO dining_menu(restaurant_id,name,meal_period,format,content,note,updated_by)
 VALUES(coral,'Pasta and grill','LUNCH','DISHES',jsonb_build_object('sections',sections),NULL,actor);
 prepared := '{"sections": [{"name": "From the kitchen", "meals": null, "dishes": [{"name": "Vegetable bao buns", "description": "Freshly prepared vegetable bao buns."}, {"name": "Chicken satay skewers", "description": "Freshly prepared chicken satay skewers."}, {"name": "Mango rice pudding", "description": "Freshly prepared mango rice pudding."}]}]}'::jsonb;
 sections := '[]'::jsonb;
 FOR section IN SELECT value FROM jsonb_array_elements(prepared->'sections') LOOP
  prepared := '[]'::jsonb;
  FOR dish IN SELECT value FROM jsonb_array_elements(section->'dishes') LOOP
   prepared := prepared || jsonb_build_array(dish || jsonb_build_object('id',uuidv7()));
  END LOOP;
  sections := sections || jsonb_build_array((section-'meals') || jsonb_build_object('id',uuidv7(),'dishes',prepared));
 END LOOP;
 INSERT INTO dining_menu(restaurant_id,name,meal_period,format,content,note,updated_by)
 VALUES(coral,'Street food','LUNCH','DISHES',jsonb_build_object('sections',sections),NULL,actor);
 prepared := '{"sections": [{"name": "From the kitchen", "meals": null, "dishes": [{"name": "Pumpkin soup", "description": "Freshly prepared pumpkin soup."}, {"name": "Roast chicken with thyme", "description": "Freshly prepared roast chicken with thyme."}, {"name": "Chocolate mousse", "description": "Freshly prepared chocolate mousse."}]}]}'::jsonb;
 sections := '[]'::jsonb;
 FOR section IN SELECT value FROM jsonb_array_elements(prepared->'sections') LOOP
  prepared := '[]'::jsonb;
  FOR dish IN SELECT value FROM jsonb_array_elements(section->'dishes') LOOP
   prepared := prepared || jsonb_build_array(dish || jsonb_build_object('id',uuidv7()));
  END LOOP;
  sections := sections || jsonb_build_array((section-'meals') || jsonb_build_object('id',uuidv7(),'dishes',prepared));
 END LOOP;
 INSERT INTO dining_menu(restaurant_id,name,meal_period,format,content,note,updated_by)
 VALUES(coral,'Welcome dinner','DINNER','DISHES',jsonb_build_object('sections',sections),'Our kitchen welcomes you aboard.',actor);
 prepared := '{"sections": [{"name": "From the kitchen", "meals": null, "dishes": [{"name": "Tomato bruschetta", "description": "Freshly prepared tomato bruschetta."}, {"name": "Mushroom risotto", "description": "Freshly prepared mushroom risotto."}, {"name": "Baked sea bass", "description": "Freshly prepared baked sea bass."}, {"name": "Tiramisu", "description": "Freshly prepared tiramisu."}]}]}'::jsonb;
 sections := '[]'::jsonb;
 FOR section IN SELECT value FROM jsonb_array_elements(prepared->'sections') LOOP
  prepared := '[]'::jsonb;
  FOR dish IN SELECT value FROM jsonb_array_elements(section->'dishes') LOOP
   prepared := prepared || jsonb_build_array(dish || jsonb_build_object('id',uuidv7()));
  END LOOP;
  sections := sections || jsonb_build_array((section-'meals') || jsonb_build_object('id',uuidv7(),'dishes',prepared));
 END LOOP;
 INSERT INTO dining_menu(restaurant_id,name,meal_period,format,content,note,updated_by)
 VALUES(coral,'Italian night','DINNER','DISHES',jsonb_build_object('sections',sections),NULL,actor);
 prepared := '{"sections": [{"name": "From the kitchen", "meals": null, "dishes": [{"name": "Ginger vegetable broth", "description": "Freshly prepared ginger vegetable broth."}, {"name": "Soy glazed salmon", "description": "Freshly prepared soy glazed salmon."}, {"name": "Stir fried greens", "description": "Freshly prepared stir fried greens."}]}]}'::jsonb;
 sections := '[]'::jsonb;
 FOR section IN SELECT value FROM jsonb_array_elements(prepared->'sections') LOOP
  prepared := '[]'::jsonb;
  FOR dish IN SELECT value FROM jsonb_array_elements(section->'dishes') LOOP
   prepared := prepared || jsonb_build_array(dish || jsonb_build_object('id',uuidv7()));
  END LOOP;
  sections := sections || jsonb_build_array((section-'meals') || jsonb_build_object('id',uuidv7(),'dishes',prepared));
 END LOOP;
 INSERT INTO dining_menu(restaurant_id,name,meal_period,format,content,note,updated_by)
 VALUES(coral,'Asian-inspired','DINNER','DISHES',jsonb_build_object('sections',sections),NULL,actor);
 prepared := '{"sections": [{"name": "From the kitchen", "meals": null, "dishes": [{"name": "Prawn cocktail", "description": "Freshly prepared prawn cocktail."}, {"name": "Grilled snapper", "description": "Freshly prepared grilled snapper."}, {"name": "Roast beef with pepper sauce", "description": "Freshly prepared roast beef with pepper sauce."}]}]}'::jsonb;
 sections := '[]'::jsonb;
 FOR section IN SELECT value FROM jsonb_array_elements(prepared->'sections') LOOP
  prepared := '[]'::jsonb;
  FOR dish IN SELECT value FROM jsonb_array_elements(section->'dishes') LOOP
   prepared := prepared || jsonb_build_array(dish || jsonb_build_object('id',uuidv7()));
  END LOOP;
  sections := sections || jsonb_build_array((section-'meals') || jsonb_build_object('id',uuidv7(),'dishes',prepared));
 END LOOP;
 INSERT INTO dining_menu(restaurant_id,name,meal_period,format,content,note,updated_by)
 VALUES(coral,'Seafood and grill','DINNER','DISHES',jsonb_build_object('sections',sections),NULL,actor);
 prepared := '{"sections": [{"name": "From the kitchen", "meals": null, "dishes": [{"name": "Roasted beetroot salad", "description": "Freshly prepared roasted beetroot salad."}, {"name": "Braised beef with rosemary", "description": "Freshly prepared braised beef with rosemary."}, {"name": "Strawberry pavlova", "description": "Freshly prepared strawberry pavlova."}]}]}'::jsonb;
 sections := '[]'::jsonb;
 FOR section IN SELECT value FROM jsonb_array_elements(prepared->'sections') LOOP
  prepared := '[]'::jsonb;
  FOR dish IN SELECT value FROM jsonb_array_elements(section->'dishes') LOOP
   prepared := prepared || jsonb_build_array(dish || jsonb_build_object('id',uuidv7()));
  END LOOP;
  sections := sections || jsonb_build_array((section-'meals') || jsonb_build_object('id',uuidv7(),'dishes',prepared));
 END LOOP;
 INSERT INTO dining_menu(restaurant_id,name,meal_period,format,content,note,updated_by)
 VALUES(coral,'Farewell dinner','DINNER','DISHES',jsonb_build_object('sections',sections),NULL,actor);
 INSERT INTO dining_menu_version(menu_id,revision,content,note,name,meal_period,deleted,actor,created_at)
 SELECT id,revision,content,note,name,meal_period,false,updated_by,origin FROM dining_menu WHERE restaurant_id=coral;
 INSERT INTO dining_menu_plan(restaurant_id,voyage_id,plan_date,meal_period,menu_id,note,revision,updated_by)
 SELECT coral,voyage,day::date,m.meal_period,m.id,
   CASE WHEN day::date=today AND m.meal_period='DINNER' THEN 'Dinner service features a welcome from the kitchen.' END,1,actor
 FROM generate_series(start_day::timestamp,end_day::timestamp,interval '1 day') day
 CROSS JOIN (VALUES ('BREAKFAST'),('LUNCH'),('DINNER')) meal(period)
 CROSS JOIN LATERAL (SELECT id,meal_period FROM dining_menu WHERE restaurant_id=coral AND meal_period=meal.period
   ORDER BY created_at,id OFFSET ((day::date-start_day) % CASE meal.period WHEN 'BREAKFAST' THEN 3 WHEN 'LUNCH' THEN 3 ELSE 5 END) LIMIT 1) m
 WHERE NOT(day::date=today+2 AND meal.period='LUNCH');
 INSERT INTO dining_menu_plan_history(restaurant_id,voyage_id,plan_date,meal_period,revision,menu_id,note,actor,created_at)
 SELECT restaurant_id,voyage_id,plan_date,meal_period,revision,menu_id,note,updated_by,origin FROM dining_menu_plan WHERE restaurant_id=coral;
 prepared := '{"sections": [{"name": "Every evening", "meals": ["DINNER"], "dishes": [{"name": "Grilled chicken breast", "description": "Freshly prepared grilled chicken breast."}, {"name": "Sirloin steak", "description": "Freshly prepared sirloin steak."}, {"name": "Spaghetti pomodoro", "description": "Freshly prepared spaghetti pomodoro."}]}, {"name": "Breakfast favourites", "meals": ["BREAKFAST"], "dishes": [{"name": "Poached eggs on toast", "description": "Freshly prepared poached eggs on toast."}, {"name": "Oat porridge", "description": "Freshly prepared oat porridge."}, {"name": "Fresh fruit plate", "description": "Freshly prepared fresh fruit plate."}]}]}'::jsonb;
 sections := '[]'::jsonb;
 FOR section IN SELECT value FROM jsonb_array_elements(prepared->'sections') LOOP
  prepared := '[]'::jsonb;
  FOR dish IN SELECT value FROM jsonb_array_elements(section->'dishes') LOOP
   prepared := prepared || jsonb_build_array(dish || jsonb_build_object('id',uuidv7()));
  END LOOP;
  sections := sections || jsonb_build_array(section || jsonb_build_object('id',uuidv7(),'dishes',prepared));
 END LOOP;
 INSERT INTO dining_permanent_menu(restaurant_id,content,revision,updated_by) VALUES (coral,jsonb_build_object('sections',sections),1,actor);
 prepared := '{"sections": [{"name": "To start", "meals": ["DINNER"], "dishes": [{"name": "Roasted tomato soup", "description": "Freshly prepared roasted tomato soup."}, {"name": "Garden salad", "description": "Freshly prepared garden salad."}, {"name": "Prawn cocktail", "description": "Freshly prepared prawn cocktail."}]}, {"name": "From the grill", "meals": ["DINNER"], "dishes": [{"name": "Sirloin steak", "description": "Freshly prepared sirloin steak."}, {"name": "Grilled salmon", "description": "Freshly prepared grilled salmon."}, {"name": "Herb chicken", "description": "Freshly prepared herb chicken."}]}, {"name": "On the side", "meals": ["DINNER"], "dishes": [{"name": "Roast potatoes", "description": "Freshly prepared roast potatoes."}, {"name": "Steamed greens", "description": "Freshly prepared steamed greens."}]}, {"name": "Something sweet", "meals": ["DINNER"], "dishes": [{"name": "Chocolate brownie", "description": "Freshly prepared chocolate brownie."}, {"name": "Vanilla ice cream", "description": "Freshly prepared vanilla ice cream."}, {"name": "Fresh fruit salad", "description": "Freshly prepared fresh fruit salad."}]}]}'::jsonb;
 sections := '[]'::jsonb;
 FOR section IN SELECT value FROM jsonb_array_elements(prepared->'sections') LOOP
  prepared := '[]'::jsonb;
  FOR dish IN SELECT value FROM jsonb_array_elements(section->'dishes') LOOP
   prepared := prepared || jsonb_build_array(dish || jsonb_build_object('id',uuidv7()));
  END LOOP;
  sections := sections || jsonb_build_array(section || jsonb_build_object('id',uuidv7(),'dishes',prepared));
 END LOOP;
 INSERT INTO dining_permanent_menu(restaurant_id,content,revision,updated_by) VALUES (harbor,jsonb_build_object('sections',sections),1,actor);
 INSERT INTO dining_permanent_menu_version(restaurant_id,revision,content,actor,created_at)
 SELECT restaurant_id,revision,content,updated_by,origin FROM dining_permanent_menu WHERE restaurant_id IN(coral,harbor);
 SELECT id INTO session FROM dining_session WHERE restaurant_id=harbor AND voyage_id=voyage AND session_date>today AND meal_period='DINNER'
 ORDER BY session_date,local_start LIMIT 1;
 IF session IS NULL THEN RAISE EXCEPTION 'Load a future Harbor Grill dinner session first'; END IF;
 SELECT content->'sections'->1->'dishes'->1->>'id' INTO dish_id FROM dining_permanent_menu WHERE restaurant_id=harbor;
 INSERT INTO dining_session_menu(session_id,mode,changes,note,revision,updated_by)
 VALUES(session,'CHANGED',jsonb_build_array(jsonb_build_object('type','REPLACE','dishId',dish_id,'name','Grilled sea bass',
 'description','Served with lemon butter and seasonal vegetables.')),'Tonight the kitchen serves sea bass in place of salmon.',1,actor);
 INSERT INTO dining_session_menu_version(session_id,revision,mode,menu_id,changes,note,actor)
 SELECT session_id,revision,mode,menu_id,changes,note,updated_by FROM dining_session_menu WHERE session_id=session;
END $$;
