grammar Vow;

network: 'edition' edition=NAT 'flow' name=NAME '{' participant+ connection* constraint* capacity* (inlet+ sample* | sample+) assertion* '}' EOF;
assertion: 'check' (count=NAT 'cases')? proposition;
participant: 'use' file=NAME ('as' aliases+=NAME (',' aliases+=NAME)*)? ('finish' states+=NAME ('|' states+=NAME)* | 'journal');
connection: 'link' sender=NAME '.' output=eventName '->' receiver=NAME '.' input=eventName;
constraint: 'avoid' eventName ('and' eventName)*;
capacity: 'capacity' name=NAME size=NAT 'when' eventName ('|' eventName)*;
inlet: 'accept' actor=NAME '.' eventName;
sample: 'offer' injection;
injection: actor=NAME '.' effect;
delivery: injection EOF;
temporal: proposition EOF;
proposition: left=disjunction (op='implies' right=disjunction)?;
disjunction: conjunction (ops+='or' conjunction)*;
conjunction: primary (ops+='and' primary)*;
primary: neg='not' nested=primary
       | '(' group=proposition ')'
       | call=NAME '(' first=proposition (',' second=proposition)? ')'
       | (eventName | flag=('finished'|'deadlock')) ('[' index=NAT ']')?;
unit: header declaration* process commitment* journal? example* EOF;
library: header declaration+ EOF;
header: 'edition' edition=NAT 'module' path 'version' revision=NAT inclusion*;
inclusion: 'import' path 'version' revision=NAT '{' selection (',' selection)* '}';
selection: member=NAME ('as' alias=NAME)?;
commitment: 'commitment' name=NAME '{'
            'issue' ('in' origin=NAME)? 'on' trigger=eventName
            'keep' local (',' local)*
            'pending' states+=NAME ('|' states+=NAME)*
            partial?
            'settle' 'on' receipt=eventName ('into' fulfilled=NAME | deadline)?
            cancellation? '}';
partial: 'partial' 'on' report=eventName 'remaining' balance=local 'from' total=local;
cancellation: 'cancel' ('in' origin=NAME)? 'on' release=eventName 'into' target=NAME
              compensation?;
compensation: 'compensate' name=NAME 'on' proof=eventName 'into' target=NAME;
deadline: 'deadline' due=local boundary=('inclusive'|'exclusive') '{'
          'check' 'on' clock=eventName 'at' reading=local
          'overdue' expired=NAME
          'receipt' 'at' stamp=local
          'timely' timely=NAME
          'late' late=NAME '}';
eventName: NAME '.' NAME;
journal: 'journal' duty=NAME 'by' key=NAME '{'
         'amend' 'by' amender=NAME
         'correct' 'by' corrector=NAME
         'reverse' 'by' reverser=NAME '}';
example: 'expect' NAME '{' trace '}'
       | 'history' NAME '{' posting+ '}';
events: (trace | 'history' '{' posting+ '}') EOF;
posting: id=SYMBOL 'at' revision=NAT (effect
       | 'amend' 'by' actor=NAME 'to' amount=NAT
       | 'correct' target=SYMBOL 'by' actor=NAME 'to' amount=NAT
       | 'reverse' target=SYMBOL 'by' actor=NAME)
       ('->' result)?;
trace: ('in' value)? entry+;
entry: effect ('->' result)?;
migration: 'edition' edition=NAT 'module' path 'version' previous=NAT '->' current=NAT
           'process' name=NAME '{' mapping* '}' EOF;
mapping: 'state' pattern '->' value
       | direction=('source'|'sink') incoming '->' effect;
path: NAME ('.' NAME)*;
declaration: 'key' NAME
           | instant='instant' NAME
           | 'type' NAME '=' 'Int' '[' low=NAT '..' high=NAT ']'
           | 'type' NAME '=' 'decimal' '[' lower=FIXED '..' upper=FIXED ']'
           | 'type' NAME '=' (maybe='optional' '[' choice ']' | 'sequence' '[' choice ',' size=NAT ']')
           | 'type' NAME '=' choice
           | direction=('source'|'sink') NAME '=' variant ('|' variant)*;
choice: NAME ('|' NAME)+;
variant: NAME ('(' field (',' field)* ')')?;
local: LOCAL | 'if' | 'then' | 'decimal' | 'optional' | 'sequence' | 'import' | 'commitment' | 'issue' | 'keep' | 'pending' | 'settle'
     | 'instant' | 'deadline' | 'inclusive' | 'exclusive' | 'check' | 'at'
     | 'overdue' | 'receipt' | 'timely' | 'late'
     | 'partial' | 'remaining' | 'from' | 'into' | 'cancel' | 'compensate'
     | 'implies' | 'or' | 'not' | 'finished' | 'deadlock'
     | 'cases' | 'capacity' | 'accept' | 'flow' | 'use' | 'finish' | 'link' | 'avoid' | 'offer'
     | 'journal' | 'history' | 'amend' | 'correct' | 'reverse' | 'to';
field: local ':' NAME;
process: 'process' name=NAME 'by' key=NAME '{'
         'state' variant ('|' variant)*
         'start' incoming '->' move
         block* 'otherwise' 'reject' fallback=NAME '}';
block: 'in' pattern '{' handler+ '}';
handler: kind=('on'|'expect') incoming ('when' condition ('and' condition)*)?
         '->' main=result ('else' '->' other=result)?;
condition: left=atom OP right=atom;
atom: local | NAT | FIXED | NAME | MILLIS | '[' (NAME (',' NAME)*)? ']';
incoming: NAME '.' pattern;
pattern: NAME ('(' binding (',' binding)* ')')?;
binding: fieldName=local ('as' alias=local)?;
result: 'reject' NAME | move;
move: value ('emit' effect)*;
effect: NAME '.' value;
value: NAME ('(' argument (',' argument)* ')')?;
argument: local ('=' (atom (operator=('+' | '-' | '*') rhs=atom)? | SYMBOL
        | 'if' condition 'then' yes=atom 'else' no=atom))?;
FIXED: ('0' | [1-9][0-9]*) '.' [0-9]+;

MILLIS: ('0' | [1-9][0-9]*) 'ms';
SYMBOL: '@' [A-Za-z0-9]+;

OP: '==' | '!=' | '<' | '<=' | '>' | '>=';
NAME: [A-Z][A-Za-z0-9]*;
LOCAL: [a-z][A-Za-z0-9]*;
NAT: '0' | [1-9][0-9]*;
SPACE: [ \t\r\n]+ -> skip;
COMMENT: '//' ~[\r\n]* -> channel(HIDDEN);
