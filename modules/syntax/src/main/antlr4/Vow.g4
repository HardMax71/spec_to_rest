grammar Vow;

unit: header declaration* process example* EOF;
library: header declaration+ EOF;
header: 'edition' edition=NAT 'module' path 'version' revision=NAT inclusion*;
inclusion: 'import' path 'version' revision=NAT '{' selection (',' selection)* '}';
selection: member=NAME ('as' alias=NAME)?;
example: 'expect' NAME '{' trace '}';
events: trace EOF;
trace: ('in' value)? entry+;
entry: effect ('->' result)?;
migration: 'edition' edition=NAT 'module' path 'version' previous=NAT '->' current=NAT
           'process' name=NAME '{' mapping* '}' EOF;
mapping: 'state' pattern '->' value
       | direction=('source'|'sink') incoming '->' effect;
path: NAME ('.' NAME)*;
declaration: 'key' NAME
           | 'type' NAME '=' 'Int' '[' low=NAT '..' high=NAT ']'
           | 'type' NAME '=' choice
           | direction=('source'|'sink') NAME '=' variant ('|' variant)*;
choice: NAME ('|' NAME)+;
variant: NAME ('(' field (',' field)* ')')?;
local: LOCAL | 'import';
field: local ':' NAME;
process: 'process' name=NAME 'by' key=NAME '{'
         'state' variant ('|' variant)*
         'start' incoming '->' move
         block* 'otherwise' 'reject' fallback=NAME '}';
block: 'in' pattern '{' handler+ '}';
handler: kind=('on'|'expect') incoming ('when' condition ('and' condition)*)?
         '->' main=result ('else' '->' other=result)?;
condition: left=atom OP right=atom;
atom: local | NAT | NAME;
incoming: NAME '.' pattern;
pattern: NAME ('(' binding (',' binding)* ')')?;
binding: fieldName=local ('as' alias=local)?;
result: 'reject' NAME | move;
move: value ('emit' effect)*;
effect: NAME '.' value;
value: NAME ('(' argument (',' argument)* ')')?;
argument: local ('=' (atom | SYMBOL))?;

SYMBOL: '@' [A-Za-z0-9]+;

OP: '==' | '!=' | '<' | '<=' | '>' | '>=';
NAME: [A-Z][A-Za-z0-9]*;
LOCAL: [a-z][A-Za-z0-9]*;
NAT: '0' | [1-9][0-9]*;
SPACE: [ \t\r\n]+ -> skip;
COMMENT: '//' ~[\r\n]* -> skip;
