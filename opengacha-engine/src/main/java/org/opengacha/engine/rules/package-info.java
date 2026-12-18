/**
 * Pull reward rules (design §8.3): a closed set of conditions and actions that map a pull event to
 * pull-specific rewards, such as spark points or currency by rarity, and to secondary rolls. The
 * evaluator reads only the event, never the account, so it is pure and its expected value exact.
 */
@NullMarked
package org.opengacha.engine.rules;

import org.jspecify.annotations.NullMarked;
