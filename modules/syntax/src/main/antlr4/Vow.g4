grammar Vow;

unit: 'edition' edition=NAT 'module' path 'version' revision=NAT declaration* process example* EOF;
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
           | direction=('source'|'sink') NAME '=' variant ('|' variant)*;
variant: NAME ('(' field (',' field)* ')')?;
field: LOCAL ':' NAME;
process: 'process' name=NAME 'by' key=NAME '{'
         'state' variant ('|' variant)*
         'start' incoming '->' move
         block* 'otherwise' 'reject' fallback=NAME '}';
block: 'in' pattern '{' handler+ '}';
handler: kind=('on'|'expect') incoming ('when' condition ('and' condition)*)?
         '->' main=result ('else' '->' other=result)?;
condition: left=atom OP right=atom;
atom: LOCAL | NAT;
incoming: NAME '.' pattern;
pattern: NAME ('(' binding (',' binding)* ')')?;
binding: fieldName=LOCAL ('as' alias=LOCAL)?;
result: 'reject' NAME | move;
move: value ('emit' effect)*;
effect: NAME '.' value;
value: NAME ('(' argument (',' argument)* ')')?;
argument: LOCAL ('=' (atom | SYMBOL))?;

SYMBOL: '@' [A-Za-z0-9]+;

OP: '==' | '!=' | '<' | '<=' | '>' | '>=';
NAME: [A-Z][A-Za-z0-9]*;
LOCAL: [a-z][A-Za-z0-9]*;
NAT: '0' | [1-9][0-9]*;
SPACE: [ \t\r\n]+ -> skip;
COMMENT: '//' ~[\r\n]* -> skip;
